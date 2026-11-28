package cn.adgry.maling.ui.screens

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.MemoryEntry
import cn.adgry.maling.data.MemoryRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MAX_IMPORT_MD_BYTES = 2 * 1024 * 1024

private enum class MemorySortMode(val label: String) {
    RECENT("最近更新"),
    SIZE_DESC("体积最大"),
    KEY_ASC("键名"),
}

internal enum class MemoryInjectStatus {
    FULL,
    TRUNCATED,
    ON_DEMAND,
}

/**
 * 计算每条记忆按 `AgentEngine.loadMemoryContext` 最新优先顺序在 4 KB 自动注入预算中的实际状态：
 * - `FULL`: 完整注入系统提示词
 * - `TRUNCATED`: 恰好跨越 4 KB 边界但剩余预算 > 64 B 且正文可用 > 16 B，按前缀截断注入
 * - `ON_DEMAND`: 超出 4 KB 预算或内容为空，仅在 AI 主动调用 `memory_read` 时读取
 */
internal fun computeMemoryInjectStatus(
    entries: List<MemoryEntry>,
    budgetBytes: Int = MemoryRepo.INJECT_BUDGET_BYTES,
): Map<String, MemoryInjectStatus> {
    if (entries.isEmpty()) return emptyMap()
    if (budgetBytes <= 0) return entries.associate { it.key to MemoryInjectStatus.ON_DEMAND }
    val ordered = entries.sortedWith(
        compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { "${it.key}.md" },
    )
    val result = LinkedHashMap<String, MemoryInjectStatus>(entries.size)
    var usedBytes = 0
    var budgetExhausted = false
    for (entry in ordered) {
        val trimmed = entry.content.trim()
        if (trimmed.isEmpty() || budgetExhausted) {
            result[entry.key] = MemoryInjectStatus.ON_DEMAND
            continue
        }
        val blockBytes = "### ${entry.key}\n$trimmed\n\n".toByteArray(Charsets.UTF_8).size
        if (usedBytes + blockBytes <= budgetBytes) {
            result[entry.key] = MemoryInjectStatus.FULL
            usedBytes += blockBytes
        } else {
            val remaining = budgetBytes - usedBytes
            val titleBytes = "### ${entry.key}\n".toByteArray(Charsets.UTF_8).size
            val avail = remaining - titleBytes - 8
            result[entry.key] = if (remaining > 64 && avail > 16) {
                MemoryInjectStatus.TRUNCATED
            } else {
                MemoryInjectStatus.ON_DEMAND
            }
            budgetExhausted = true
        }
    }
    return result
}

internal fun computeMemoryFormattedTotalBytes(entries: List<MemoryEntry>): Long =
    entries.sumOf { entry ->
        val trimmed = entry.content.trim()
        if (trimmed.isEmpty()) {
            0L
        } else {
            "### ${entry.key}\n$trimmed\n\n".toByteArray(Charsets.UTF_8).size.toLong()
        }
    }

private data class MarkdownFenceMarker(val ch: Char, val len: Int)

private fun parseMarkdownFenceOpen(line: String): MarkdownFenceMarker? {
    var i = 0
    while (i < line.length && i < 4 && line[i] == ' ') i++
    if (i > 3 || i >= line.length) return null
    val ch = line[i]
    if (ch != '`' && ch != '~') return null
    var len = 0
    while (i + len < line.length && line[i + len] == ch) len++
    if (len < 3) return null
    val info = line.substring(i + len)
    // Per CommonMark §4.5, info strings for backtick code blocks cannot contain backtick characters.
    if (ch == '`' && info.contains('`')) return null
    return MarkdownFenceMarker(ch, len)
}

private fun isMarkdownFenceClose(line: String, active: MarkdownFenceMarker): Boolean {
    var i = 0
    while (i < line.length && i < 4 && line[i] == ' ') i++
    if (i > 3 || i >= line.length || line[i] != active.ch) return false
    var len = 0
    while (i + len < line.length && line[i + len] == active.ch) len++
    if (len < active.len) return false
    for (j in (i + len) until line.length) {
        val c = line[j]
        if (c != ' ' && c != '\t') return false
    }
    return true
}

private fun allocateUniqueMemoryKey(baseKey: String, existing: Set<String>): String {
    if (baseKey !in existing) return baseKey
    var suffix = 2
    while (true) {
        val tag = "_$suffix"
        val maxBase = (MemoryRepo.MAX_KEY_LEN - tag.length).coerceAtLeast(1)
        val trimmedBase = baseKey.take(maxBase).trimEnd('.', '_', '-')
        val candidate = (if (trimmedBase.isEmpty()) "mem" else trimmedBase) + tag
        if (candidate !in existing && MemoryRepo.validateKey(candidate).isSuccess) {
            return candidate
        }
        suffix++
    }
}

/**
 * 解析 `maling_memories_*.md` 或常规 Markdown 笔记中的 `# key` / `## key` 章节为 `(key, content)` 列表。
 * 按 CommonMark 围栏规则忽略代码块内的 `#` 注释，剥离 UTF-8 BOM、导出元信息引用行（`> 更新于 ...`）与段间分隔线 `---`，
 * 并对清洗后发生碰撞的键名自动追加 `_2`、`_3` 后缀避免静默覆盖。
 */
internal fun parseMemoriesMarkdown(raw: String): List<Pair<String, String>> {
    val normalized = raw.removePrefix("\uFEFF")
    if (normalized.isBlank()) return emptyList()
    val lines = normalized.replace("\r\n", "\n").replace('\r', '\n').lines()
    val h2Regex = Regex("^##\\s+(.+?)\\s*$")
    val h1Regex = Regex("^#\\s+(.+?)\\s*$")
    val exportMetaQuoteRegex = Regex("^>\\s*更新于\\s+.*·\\s*\\d+\\s*B\\s*$")
    val hrRegex = Regex("^\\s*-{3,}\\s*$")

    // 统计非代码块内的 H1/H2 数量：
    // - 含 0~1 个 H1 且存在 H2（如 `MemoryRepo.exportMarkdown()` 导出的单标题 + 多 `## key`）按 H2 分段；
    // - 含多个 H1 的笔记即使正文内夹带 `## 子标题` 也按 H1 分段。
    var h1Count = 0
    var h2Count = 0
    var scanFence: MarkdownFenceMarker? = null
    for (line in lines) {
        if (scanFence != null) {
            if (isMarkdownFenceClose(line, scanFence)) scanFence = null
            continue
        }
        val opened = parseMarkdownFenceOpen(line)
        if (opened != null) {
            scanFence = opened
            continue
        }
        when {
            h2Regex.matches(line) -> h2Count++
            h1Regex.matches(line) -> h1Count++
        }
    }
    val headingRegex = if (h2Count > 0 && h1Count <= 1) h2Regex else h1Regex

    val sections = LinkedHashMap<String, String>()
    var currentRawKey: String? = null
    val bodyLines = mutableListOf<String>()
    var activeFence: MarkdownFenceMarker? = null

    fun flushCurrent() {
        val rawHeading = currentRawKey ?: return
        val sanitizedKey = sanitizeImportedMemoryKey(rawHeading) ?: return
        var startIdx = 0
        while (startIdx < bodyLines.size && bodyLines[startIdx].isBlank()) startIdx++
        if (startIdx < bodyLines.size && exportMetaQuoteRegex.matches(bodyLines[startIdx].trim())) {
            startIdx++
            while (startIdx < bodyLines.size && bodyLines[startIdx].isBlank()) startIdx++
        }
        var endIdx = bodyLines.size
        while (endIdx > startIdx && (bodyLines[endIdx - 1].isBlank() || hrRegex.matches(bodyLines[endIdx - 1]))) {
            endIdx--
        }
        val content = bodyLines.subList(startIdx, endIdx).joinToString("\n").trim()
        if (content.isNotEmpty()) {
            val uniqueKey = allocateUniqueMemoryKey(sanitizedKey, sections.keys)
            sections[uniqueKey] = content
        }
    }

    for (line in lines) {
        if (activeFence != null) {
            if (isMarkdownFenceClose(line, activeFence)) activeFence = null
            if (currentRawKey != null) bodyLines.add(line)
            continue
        }
        val opened = parseMarkdownFenceOpen(line)
        if (opened != null) {
            activeFence = opened
            if (currentRawKey != null) bodyLines.add(line)
            continue
        }
        val match = headingRegex.matchEntire(line)
        if (match != null) {
            flushCurrent()
            currentRawKey = match.groupValues[1].trim()
            bodyLines.clear()
            continue
        }
        if (currentRawKey != null) {
            bodyLines.add(line)
        }
    }
    flushCurrent()
    return sections.entries.map { it.key to it.value }
}

private fun sanitizeImportedMemoryKey(rawHeading: String): String? {
    val trimmed = rawHeading.trim().trim('#').trim()
    if (trimmed.isEmpty()) return null
    if (MemoryRepo.validateKey(trimmed).isSuccess) return trimmed
    val cleaned = trimmed
        .replace(Regex("[^a-zA-Z0-9._\\u4e00-\\u9fff-]+"), "_")
        .replace(Regex("\\.{2,}"), "_")
        .replace(Regex("_+"), "_")
        .trim('.', '_', '-')
        .take(MemoryRepo.MAX_KEY_LEN)
    return MemoryRepo.validateKey(cleaned).getOrNull()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryVaultScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val repo = remember(ctx) { MemoryRepo(ctx) }

    var allEntries by remember { mutableStateOf<List<MemoryEntry>>(emptyList()) }
    var totalBytes by remember { mutableStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(MemorySortMode.RECENT) }

    fun handleBack() {
        if (busy) {
            vm.toast.value = "正在处理，请稍候…"
            return
        }
        onBack()
    }

    BackHandler(onBack = ::handleBack)

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<MemoryEntry?>(null) }
    var renamingEntry by remember { mutableStateOf<MemoryEntry?>(null) }
    var deletingEntry by remember { mutableStateOf<MemoryEntry?>(null) }
    val pendingMemoryKey by vm.pendingMemoryKey.collectAsState()

    LaunchedEffect(refreshTick) {
        loading = true
        val (loaded, formattedBytes) = withContext(Dispatchers.IO) {
            val list = repo.list()
            list to computeMemoryFormattedTotalBytes(list)
        }
        allEntries = loaded
        totalBytes = formattedBytes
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

    val injectStatusMap = remember(allEntries) {
        computeMemoryInjectStatus(allEntries, MemoryRepo.INJECT_BUDGET_BYTES)
    }

    val filteredEntries = remember(allEntries, searchQuery, sortMode) {
        val q = searchQuery.trim()
        val matched = if (q.isEmpty()) {
            allEntries
        } else {
            allEntries.filter { e ->
                e.key.contains(q, ignoreCase = true) || e.content.contains(q, ignoreCase = true)
            }
        }
        when (sortMode) {
            MemorySortMode.RECENT -> matched.sortedWith(
                compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { it.key },
            )
            MemorySortMode.SIZE_DESC -> matched.sortedWith(
                compareByDescending<MemoryEntry> { it.sizeBytes }.thenByDescending { it.updatedAt },
            )
            MemorySortMode.KEY_ASC -> matched.sortedWith(
                compareBy<MemoryEntry> { it.key.lowercase(Locale.ROOT) }.thenBy { it.key },
            )
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    try {
                        val rawText = ctx.contentResolver.openInputStream(uri)?.use { input ->
                            val out = ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            var total = 0
                            while (true) {
                                if (Thread.currentThread().isInterrupted) throw CancellationException("读取已取消")
                                val n = input.read(buf)
                                if (n <= 0) break
                                if (total + n > MAX_IMPORT_MD_BYTES) {
                                    throw IllegalArgumentException("导入文件超过 2 MB 限制")
                                }
                                out.write(buf, 0, n)
                                total += n
                            }
                            out.toString(Charsets.UTF_8.name())
                        } ?: error("无法读取所选文件")

                        val parsed = parseMemoriesMarkdown(rawText)
                        if (parsed.isEmpty()) {
                            throw IllegalArgumentException("未识别到有效的 `# key` 或 `## key` 记忆章节")
                        }
                        var savedCount = 0
                        for ((key, content) in parsed) {
                            if (repo.save(key, content).isSuccess) {
                                savedCount++
                            }
                        }
                        if (savedCount == 0) {
                            throw IllegalArgumentException("未能保存任何有效记忆条目")
                        }
                        Result.success(savedCount)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
                res.fold(
                    onSuccess = { count ->
                        refreshTick++
                        vm.toast.value = "已导入 $count 条记忆"
                    },
                    onFailure = { err ->
                        vm.toast.value = "导入失败：${err.message ?: "未知错误"}"
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                busy = false
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val md = repo.exportMarkdown()
                        ctx.contentResolver.openOutputStream(uri)?.use { os ->
                            os.write(md.toByteArray(Charsets.UTF_8))
                            os.flush()
                        } ?: error("无法打开导出文件流")
                    }
                }
                res.fold(
                    onSuccess = { vm.toast.value = "已导出长期记忆 Markdown" },
                    onFailure = { vm.toast.value = "导出失败：${it.message ?: "未知错误"}" },
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                busy = false
            }
        }
    }

    val cardBorder = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    val cardColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("长期记忆库", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = ::handleBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        enabled = !busy,
                        onClick = { importLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) },
                    ) {
                        Icon(Icons.Filled.FileUpload, contentDescription = "导入 Markdown")
                    }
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
            if (busy || (loading && allEntries.isNotEmpty())) {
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
                    val activeInjectCount = if (settings.autoInjectMemory) {
                        injectStatusMap.values.count { it != MemoryInjectStatus.ON_DEMAND }
                    } else {
                        0
                    }
                    val hasBudgetOverflow = allEntries.any { entry ->
                        entry.content.isNotBlank() &&
                            injectStatusMap[entry.key] != MemoryInjectStatus.FULL
                    }
                    val overBudget = totalBytes > budget || hasBudgetOverflow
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
                                        "自动注入预算（$activeInjectCount/${allEntries.size} 条生效）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "${formatMemorySize(totalBytes)} / 4.0 KB",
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
                                        "总记忆已超出 4KB 自动注入上限：带「仅按需」徽章的条目仅在 AI 主动调用 memory_read 时读取，可按「体积最大」排序精简。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. 搜索框 + 排序切换芯片
                item(key = "search_and_sort") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MemorySortMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = sortMode == mode,
                                    onClick = { sortMode = mode },
                                    label = { Text(mode.label, maxLines = 1) },
                                )
                            }
                        }
                    }
                }

                // 3. 列表状态 / 空态 / 条目卡片（已有条目刷新时不卸载列表，保留滚动位置）
                if (loading && allEntries.isEmpty()) {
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
                                        "你可以手动记录个人偏好、项目规范或常用信息，也可从 Markdown 批量导入；AI 对话中调用 memory_save 也会自动沉淀到这里。"
                                    } else {
                                        "试试其他关键字，或清除搜索词查看全部条目。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (allEntries.isEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Button(
                                        enabled = !busy,
                                        onClick = { if (!busy) showCreateDialog = true },
                                    ) {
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
                        val effectiveInjectStatus = if (settings.autoInjectMemory) {
                            injectStatusMap[entry.key] ?: MemoryInjectStatus.ON_DEMAND
                        } else {
                            MemoryInjectStatus.ON_DEMAND
                        }
                        MemoryEntryCard(
                            entry = entry,
                            injectStatus = effectiveInjectStatus,
                            busy = busy,
                            cardColors = cardColors,
                            cardBorder = cardBorder,
                            onCopy = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText(entry.key, entry.content)),
                                    )
                                    vm.toast.value = "已复制记忆：${entry.key}"
                                }
                            },
                            onEdit = { if (!busy) editingEntry = entry },
                            onRename = { if (!busy) renamingEntry = entry },
                            onDelete = { if (!busy) deletingEntry = entry },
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
                    try {
                        val res = withContext(Dispatchers.IO) { repo.save(key, content) }
                        res.fold(
                            onSuccess = {
                                showCreateDialog = false
                                refreshTick++
                                vm.toast.value = "已保存记忆：${it.key}"
                            },
                            onFailure = { vm.toast.value = it.message ?: "保存失败" },
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } finally {
                        busy = false
                    }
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
                    try {
                        val res = withContext(Dispatchers.IO) { repo.save(key, content) }
                        res.fold(
                            onSuccess = {
                                editingEntry = null
                                refreshTick++
                                vm.toast.value = "已更新记忆：${it.key}"
                            },
                            onFailure = { vm.toast.value = it.message ?: "保存失败" },
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } finally {
                        busy = false
                    }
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
                        if (busy) return@Button
                        val trimmed = newKeyInput.trim()
                        busy = true
                        scope.launch {
                            try {
                                val res = withContext(Dispatchers.IO) { repo.rename(target.key, trimmed) }
                                res.fold(
                                    onSuccess = {
                                        renamingEntry = null
                                        refreshTick++
                                        vm.toast.value = "已重命名为：${it.key}"
                                    },
                                    onFailure = { vm.toast.value = it.message ?: "重命名失败" },
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } finally {
                                busy = false
                            }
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
                        if (busy) return@Button
                        busy = true
                        scope.launch {
                            try {
                                val ok = withContext(Dispatchers.IO) { repo.delete(target.key) }
                                deletingEntry = null
                                if (ok) {
                                    refreshTick++
                                    vm.toast.value = "已删除记忆：${target.key}"
                                } else {
                                    vm.toast.value = "删除失败或记忆已不存在"
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } finally {
                                busy = false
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
    injectStatus: MemoryInjectStatus,
    busy: Boolean,
    cardColors: androidx.compose.material3.CardColors,
    cardBorder: BorderStroke,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val timeText = remember(entry.updatedAt) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(entry.updatedAt))
    }
    val badgeBg = when (injectStatus) {
        MemoryInjectStatus.FULL -> MaterialTheme.colorScheme.primaryContainer
        MemoryInjectStatus.TRUNCATED -> MaterialTheme.colorScheme.tertiaryContainer
        MemoryInjectStatus.ON_DEMAND -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val badgeFg = when (injectStatus) {
        MemoryInjectStatus.FULL -> MaterialTheme.colorScheme.onPrimaryContainer
        MemoryInjectStatus.TRUNCATED -> MaterialTheme.colorScheme.onTertiaryContainer
        MemoryInjectStatus.ON_DEMAND -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeText = when (injectStatus) {
        MemoryInjectStatus.FULL -> "自动注入"
        MemoryInjectStatus.TRUNCATED -> "自动注入·截断"
        MemoryInjectStatus.ON_DEMAND -> "仅按需"
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !busy, onClick = onEdit),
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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    color = badgeBg,
                    border = if (injectStatus == MemoryInjectStatus.ON_DEMAND) {
                        BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
                    } else {
                        null
                    },
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = badgeFg,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = formatMemorySize(entry.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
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
                        onClick = onCopy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = onEdit,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("编辑", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = onRename,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Filled.DriveFileRenameOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重命名", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        enabled = !busy,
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
