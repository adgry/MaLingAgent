package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.data.MemoryEntry
import cn.adgry.maling.data.PromptTemplate
import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.data.StarterRecipe
import cn.adgry.maling.data.WorkflowMacro
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.theme.LocalCodeFontFamily
import java.util.Locale

/** 解耦的斜杠命令条目（供 [ComposerAutocompletePopup] 与 ChatScreen 共享） */
data class SlashCommandItem(
    val name: String,
    val desc: String,
    val takesArg: Boolean = false,
)

private enum class SlashPaletteCategory(val label: String) {
    ALL("全部"),
    COMMANDS("命令"),
    TEMPLATES("模板"),
    WORKFLOWS("工作流"),
    SKILLS("技能"),
}

private enum class AtMentionCategory(val label: String) {
    ALL("全部"),
    FILES("文件"),
    MEMORIES("记忆"),
    KNOWLEDGE("知识库"),
}

private sealed interface SlashPaletteRow {
    val stableKey: String
    val category: SlashPaletteCategory

    data class Command(val item: SlashCommandItem) : SlashPaletteRow {
        override val stableKey: String = "cmd:${item.name.lowercase(Locale.ROOT)}"
        override val category: SlashPaletteCategory = SlashPaletteCategory.COMMANDS
    }

    data class Template(
        val id: String,
        val title: String,
        val subtitle: String,
        val templateText: String,
        val launchArena: Boolean,
    ) : SlashPaletteRow {
        override val stableKey: String = "tpl:$id"
        override val category: SlashPaletteCategory = SlashPaletteCategory.TEMPLATES
    }

    data class Workflow(val macro: WorkflowMacro) : SlashPaletteRow {
        override val stableKey: String = "wf:${macro.id}"
        override val category: SlashPaletteCategory = SlashPaletteCategory.WORKFLOWS
    }

    data class Skill(val skill: SkillRepo.Skill) : SlashPaletteRow {
        override val stableKey: String = "sk:${skill.name.lowercase(Locale.ROOT)}"
        override val category: SlashPaletteCategory = SlashPaletteCategory.SKILLS
    }
}

private sealed interface AtMentionRow {
    val stableKey: String
    val category: AtMentionCategory

    data class WorkspaceFile(val entry: WorkspaceRepo.Entry, val isImage: Boolean) : AtMentionRow {
        override val stableKey: String = "file:${entry.relativePath}"
        override val category: AtMentionCategory = AtMentionCategory.FILES
    }

    data class Memory(val entry: MemoryEntry) : AtMentionRow {
        override val stableKey: String = "mem:${entry.key}"
        override val category: AtMentionCategory = AtMentionCategory.MEMORIES
    }

    data class KnowledgeDoc(val entry: WorkspaceRepo.Entry) : AtMentionRow {
        override val stableKey: String = "rag:${entry.relativePath}"
        override val category: AtMentionCategory = AtMentionCategory.KNOWLEDGE
    }
}

private val POPUP_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

/**
 * W21 Claude Mobile 统一 `/` 命令面板 & `@` 上下文引用浮层：
 * - `/` 面板支持分类筛选（全部 / 命令 / 模板 / 工作流 / 技能）与模糊匹配；
 * - `@` 面板支持统一引用工作区文件、长期记忆（[MemoryEntry]）与一键钉选知识库文档（RAG）。
 */
@Composable
fun ComposerAutocompletePopup(
    input: String,
    atMatch: MatchResult?,
    slashCommands: List<SlashCommandItem>,
    promptTemplates: List<PromptTemplate>,
    starterRecipes: List<StarterRecipe>,
    workflowMacros: List<WorkflowMacro>,
    installedSkills: List<SkillRepo.Skill>,
    workspaceFiles: List<WorkspaceRepo.Entry>,
    memories: List<MemoryEntry>,
    formatSize: (Long) -> String,
    onSelectSlashCommand: (SlashCommandItem) -> Unit,
    onSelectTemplate: (title: String, template: String, launchArena: Boolean) -> Unit,
    onSelectWorkflow: (WorkflowMacro) -> Unit,
    onSelectSkill: (SkillRepo.Skill) -> Unit,
    onSelectWorkspaceFile: (entry: WorkspaceRepo.Entry, replaceRange: IntRange) -> Unit,
    onSelectMemory: (entry: MemoryEntry, replaceRange: IntRange) -> Unit,
    onPinKnowledgeFile: (entry: WorkspaceRepo.Entry, replaceRange: IntRange) -> Unit,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val isSlashActive = input.startsWith("/") &&
        input.length <= 40 &&
        !input.contains(" ") &&
        !input.contains("\n")
    val atQuery = if (!isSlashActive) atMatch?.groupValues?.getOrNull(1) else null

    if (!isSlashActive && atQuery == null) return

    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val isAmoled = scheme.background == Color.Black
    val cardBg = when {
        isAmoled -> Color(0xFF121210)
        isDark -> scheme.surfaceContainerLow
        else -> scheme.surfaceContainerLowest
    }
    val codeFont = LocalCodeFontFamily.current
    val density = LocalDensity.current
    val maxListHeight = if (WindowInsets.ime.getBottom(density) > 0) 156.dp else 220.dp

    if (isSlashActive) {
        val rawQuery = input.removePrefix("/").trim()
        var selectedCategory by remember(isSlashActive) { mutableStateOf(SlashPaletteCategory.ALL) }

        val allRows = remember(slashCommands, promptTemplates, starterRecipes, workflowMacros, installedSkills) {
            val out = ArrayList<SlashPaletteRow>()
            val seenCmds = HashSet<String>()
            slashCommands.forEach { cmd ->
                val key = cmd.name.lowercase(Locale.ROOT)
                if (seenCmds.add(key)) {
                    out += SlashPaletteRow.Command(cmd)
                }
            }
            val seenTplTitles = HashSet<String>()
            promptTemplates.forEach { tpl ->
                if (seenTplTitles.add(tpl.title.lowercase(Locale.ROOT))) {
                    out += SlashPaletteRow.Template(
                        id = tpl.id,
                        title = tpl.title,
                        subtitle = tpl.category.ifBlank { "提示词模板" },
                        templateText = tpl.content,
                        launchArena = false,
                    )
                }
            }
            starterRecipes.forEach { recipe ->
                if (seenTplTitles.add(recipe.title.lowercase(Locale.ROOT))) {
                    out += SlashPaletteRow.Template(
                        id = "recipe_${recipe.id}",
                        title = recipe.title,
                        subtitle = recipe.subtitle.ifBlank { "精选场景模板" },
                        templateText = recipe.promptTemplate,
                        launchArena = recipe.launchArena,
                    )
                }
            }
            workflowMacros.forEach { macro ->
                out += SlashPaletteRow.Workflow(macro)
            }
            installedSkills.filter { it.enabled }.forEach { sk ->
                if (seenCmds.add("/${sk.name.lowercase(Locale.ROOT)}")) {
                    out += SlashPaletteRow.Skill(sk)
                }
            }
            out
        }

        val filtered = remember(allRows, rawQuery, selectedCategory) {
            allRows.asSequence()
                .filter { selectedCategory == SlashPaletteCategory.ALL || it.category == selectedCategory }
                .mapNotNull { row ->
                    val score = when (row) {
                        is SlashPaletteRow.Command -> paletteMatchScore(rawQuery, row.item.name.removePrefix("/"), row.item.desc)
                        is SlashPaletteRow.Template -> paletteMatchScore(rawQuery, row.title, row.subtitle)
                        is SlashPaletteRow.Workflow -> paletteMatchScore(rawQuery, row.macro.name, row.macro.description)
                        is SlashPaletteRow.Skill -> paletteMatchScore(rawQuery, row.skill.name, row.skill.description)
                    }
                    if (score >= 0) row to score else null
                }
                .sortedBy { it.second }
                .map { it.first }
                .take(18)
                .toList()
        }

        if (filtered.isEmpty() && selectedCategory == SlashPaletteCategory.ALL) return

        Surface(
            color = cardBg,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, scheme.outlineVariant),
            shadowElevation = 2.dp,
            tonalElevation = 0.dp,
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        SlashPaletteCategory.entries.forEach { cat ->
                            PaletteCategoryPill(
                                label = cat.label,
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                            )
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "关闭命令面板",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.65f))
                if (filtered.isEmpty()) {
                    Text(
                        text = "当前分类下无匹配项",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxListHeight),
                    ) {
                        items(filtered, key = { it.stableKey }) { row ->
                            when (row) {
                                is SlashPaletteRow.Command -> PaletteItemRow(
                                    icon = Icons.Filled.Terminal,
                                    title = row.item.name,
                                    subtitle = row.item.desc,
                                    badge = "命令",
                                    useCodeFontTitle = true,
                                    codeFont = codeFont,
                                    onClick = { onSelectSlashCommand(row.item) },
                                )
                                is SlashPaletteRow.Template -> PaletteItemRow(
                                    icon = Icons.Filled.AutoAwesome,
                                    title = row.title,
                                    subtitle = row.subtitle,
                                    badge = "模板",
                                    useCodeFontTitle = false,
                                    codeFont = codeFont,
                                    onClick = { onSelectTemplate(row.title, row.templateText, row.launchArena) },
                                )
                                is SlashPaletteRow.Workflow -> PaletteItemRow(
                                    icon = Icons.Filled.Bolt,
                                    title = row.macro.name,
                                    subtitle = row.macro.description.ifBlank { "${row.macro.steps.size} 步工作流" },
                                    badge = "工作流",
                                    useCodeFontTitle = false,
                                    codeFont = codeFont,
                                    onClick = { onSelectWorkflow(row.macro) },
                                )
                                is SlashPaletteRow.Skill -> PaletteItemRow(
                                    icon = Icons.Filled.Extension,
                                    title = "/${row.skill.name}",
                                    subtitle = row.skill.description.ifBlank { "已安装技能" },
                                    badge = "技能",
                                    useCodeFontTitle = true,
                                    codeFont = codeFont,
                                    onClick = { onSelectSkill(row.skill) },
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    // ============ 统一 @ 上下文引用面板（文件 / 记忆 / 知识库） ============
    val replaceRange = atMatch?.range ?: return
    val query = atQuery.orEmpty().trim()
    var selectedAtCategory by remember(atQuery != null) { mutableStateOf(AtMentionCategory.ALL) }

    val atRows = remember(workspaceFiles, memories, query, selectedAtCategory) {
        val out = ArrayList<AtMentionRow>()
        val fileLimit = if (selectedAtCategory == AtMentionCategory.ALL) 6 else 12
        val memLimit = if (selectedAtCategory == AtMentionCategory.ALL) 4 else 12
        val kbLimit = if (selectedAtCategory == AtMentionCategory.ALL) 4 else 12

        if (selectedAtCategory == AtMentionCategory.ALL || selectedAtCategory == AtMentionCategory.FILES) {
            workspaceFiles.asSequence()
                .filter { query.isEmpty() || it.relativePath.contains(query, ignoreCase = true) || it.name.contains(query, ignoreCase = true) }
                .take(fileLimit)
                .forEach { entry ->
                    val isImg = entry.file.extension.lowercase(Locale.ROOT) in POPUP_IMAGE_EXTS
                    out += AtMentionRow.WorkspaceFile(entry, isImg)
                }
        }
        if (selectedAtCategory == AtMentionCategory.ALL || selectedAtCategory == AtMentionCategory.MEMORIES) {
            memories.asSequence()
                .filter { query.isEmpty() || it.key.contains(query, ignoreCase = true) || it.content.contains(query, ignoreCase = true) }
                .take(memLimit)
                .forEach { entry ->
                    out += AtMentionRow.Memory(entry)
                }
        }
        if (selectedAtCategory == AtMentionCategory.ALL || selectedAtCategory == AtMentionCategory.KNOWLEDGE) {
            workspaceFiles.asSequence()
                .filter { it.file.extension.lowercase(Locale.ROOT) !in POPUP_IMAGE_EXTS }
                .filter { query.isEmpty() || it.relativePath.contains(query, ignoreCase = true) || it.name.contains(query, ignoreCase = true) }
                .take(kbLimit)
                .forEach { entry ->
                    out += AtMentionRow.KnowledgeDoc(entry)
                }
        }
        out
    }

    if (atRows.isEmpty() && selectedAtCategory == AtMentionCategory.ALL) return

    Surface(
        color = cardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.5.dp, scheme.outlineVariant),
        shadowElevation = 2.dp,
        tonalElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                ) {
                    AtMentionCategory.entries.forEach { cat ->
                        PaletteCategoryPill(
                            label = cat.label,
                            selected = selectedAtCategory == cat,
                            onClick = { selectedAtCategory = cat },
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭引用面板",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.65f))
            if (atRows.isEmpty()) {
                Text(
                    text = when (selectedAtCategory) {
                        AtMentionCategory.MEMORIES -> "暂无匹配长期记忆"
                        AtMentionCategory.KNOWLEDGE -> "暂无可钉选工作区文档"
                        else -> "暂无匹配工作区文件"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxListHeight),
                ) {
                    items(atRows, key = { it.stableKey }) { row ->
                        when (row) {
                            is AtMentionRow.WorkspaceFile -> PaletteItemRow(
                                icon = if (row.isImage) Icons.Filled.Image else Icons.Filled.Description,
                                title = row.entry.relativePath,
                                subtitle = formatSize(row.entry.size),
                                badge = if (row.isImage) "图片" else "附件",
                                useCodeFontTitle = true,
                                codeFont = codeFont,
                                onClick = { onSelectWorkspaceFile(row.entry, replaceRange) },
                            )
                            is AtMentionRow.Memory -> {
                                val snippet = row.entry.content
                                    .replace('\n', ' ')
                                    .trim()
                                    .take(64)
                                PaletteItemRow(
                                    icon = Icons.Filled.Psychology,
                                    title = row.entry.key,
                                    subtitle = snippet.ifBlank { "长期记忆" },
                                    badge = "记忆",
                                    useCodeFontTitle = true,
                                    codeFont = codeFont,
                                    onClick = { onSelectMemory(row.entry, replaceRange) },
                                )
                            }
                            is AtMentionRow.KnowledgeDoc -> PaletteItemRow(
                                icon = Icons.Filled.MenuBook,
                                title = row.entry.relativePath,
                                subtitle = "钉选文档并开启工作区知识库 RAG",
                                badge = "知识库",
                                useCodeFontTitle = true,
                                codeFont = codeFont,
                                onClick = { onPinKnowledgeFile(row.entry, replaceRange) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteCategoryPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh.copy(alpha = 0.72f))
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.7f),
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun PaletteItemRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    useCodeFontTitle: Boolean,
    codeFont: androidx.compose.ui.text.font.FontFamily,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = scheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontFamily = if (useCodeFontTitle) codeFont else MaterialTheme.typography.bodySmall.fontFamily,
                ),
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(2.dp))
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = scheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** 轻量模糊匹配评分（0=前缀命中，1=子串命中，2=子序列命中，-1=不匹配） */
private fun paletteMatchScore(query: String, primary: String, secondary: String): Int {
    if (query.isEmpty()) return 0
    val q = query.lowercase(Locale.ROOT)
    val p = primary.lowercase(Locale.ROOT)
    val s = secondary.lowercase(Locale.ROOT)
    return when {
        p.startsWith(q) -> 0
        p.contains(q) -> 1
        s.contains(q) -> 2
        isSubsequence(q, p) -> 3
        else -> -1
    }
}

private fun isSubsequence(needle: String, haystack: String): Boolean {
    var ni = 0
    for (ch in haystack) {
        if (ni < needle.length && ch == needle[ni]) ni++
    }
    return ni == needle.length
}
