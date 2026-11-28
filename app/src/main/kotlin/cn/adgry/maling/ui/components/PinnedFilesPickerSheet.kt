package cn.adgry.maling.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.data.FileCheckpointRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

const val PINNED_FILES_MAX_TOTAL_BYTES: Long = 64L * 1024L
const val PINNED_FILE_MAX_SINGLE_BYTES: Long = 24L * 1024L
private const val PINNED_SCAN_MAX_DEPTH = 8
private const val PINNED_SCAN_MAX_FILES = 300

data class WorkspaceFileCandidate(
    val relPath: String,
    val name: String,
    val sizeBytes: Long,
    val isBinary: Boolean,
    val tooLarge: Boolean,
) {
    val isEligible: Boolean get() = !isBinary && !tooLarge
}

data class PinnedBudgetState(
    val usedBytes: Long,
    val maxBytes: Long = PINNED_FILES_MAX_TOTAL_BYTES,
    val pinnedCount: Int,
) {
    val usageFraction: Float
        get() = if (maxBytes <= 0L) 0f else (usedBytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)
    val isNearLimit: Boolean
        get() = maxBytes > 0L && usedBytes >= (maxBytes * 3L) / 4L
    val isOverLimit: Boolean
        get() = maxBytes > 0L && usedBytes > maxBytes
}

/**
 * 扫描工作区文件用于「固定到会话上下文」选择器（不跟随符号链接，严格校验规范路径在工作区内）。
 */
internal fun scanWorkspaceCandidates(
    workspaceRoot: File,
    maxFiles: Int = PINNED_SCAN_MAX_FILES,
): List<WorkspaceFileCandidate> {
    val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return emptyList()
    if (!rootCanon.isDirectory) return emptyList()
    val rootPrefix = if (rootCanon.path.endsWith(File.separator)) rootCanon.path else rootCanon.path + File.separator
    val rootPath = rootCanon.toPath()
    val out = ArrayList<WorkspaceFileCandidate>()
    val cap = maxFiles.coerceAtLeast(1)

    runCatching {
        Files.walkFileTree(
            rootPath,
            emptySet<FileVisitOption>(),
            PINNED_SCAN_MAX_DEPTH,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (out.size >= cap) return FileVisitResult.TERMINATE
                    if (dir == rootPath) return FileVisitResult.CONTINUE
                    val name = dir.fileName?.toString().orEmpty()
                    if (name.startsWith(".") || Files.isSymbolicLink(dir)) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    val dirCanon = runCatching { dir.toFile().canonicalPath }.getOrNull()
                        ?: return FileVisitResult.SKIP_SUBTREE
                    if (!dirCanon.startsWith(rootPrefix)) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (out.size >= cap) return FileVisitResult.TERMINATE
                    if (Files.isSymbolicLink(file) || !attrs.isRegularFile) {
                        return FileVisitResult.CONTINUE
                    }
                    val f = file.toFile()
                    if (f.name.startsWith(".")) return FileVisitResult.CONTINUE
                    val canon = runCatching { f.canonicalFile }.getOrNull() ?: return FileVisitResult.CONTINUE
                    if (!canon.path.startsWith(rootPrefix)) return FileVisitResult.CONTINUE
                    val rel = runCatching { canon.relativeTo(rootCanon).invariantSeparatorsPath }.getOrNull()
                        ?: return FileVisitResult.CONTINUE
                    if (rel.isEmpty()) return FileVisitResult.CONTINUE
                    val size = attrs.size().coerceAtLeast(0L)
                    val tooLarge = size > PINNED_FILE_MAX_SINGLE_BYTES
                    val isBin = if (tooLarge) false else FileCheckpointRepo.isBinaryFile(canon)
                    out.add(
                        WorkspaceFileCandidate(
                            relPath = rel,
                            name = canon.name,
                            sizeBytes = size,
                            isBinary = isBin,
                            tooLarge = tooLarge,
                        ),
                    )
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    FileVisitResult.CONTINUE
            },
        )
    }

    return out.sortedWith(
        compareByDescending<WorkspaceFileCandidate> { it.isEligible }
            .thenBy { it.relPath.lowercase(Locale.ROOT) },
    )
}

/** 计算当前已固定文件占用的字节预算。 */
internal fun computePinnedBudget(
    candidates: List<WorkspaceFileCandidate>,
    pinnedRelPaths: List<String>,
): PinnedBudgetState {
    val pinnedSet = pinnedRelPaths.toSet()
    val sizeByPath = candidates.associateBy({ it.relPath }, { it.sizeBytes })
    var used = 0L
    for (rel in pinnedSet) {
        used += sizeByPath[rel] ?: 0L
    }
    return PinnedBudgetState(
        usedBytes = used,
        maxBytes = PINNED_FILES_MAX_TOTAL_BYTES,
        pinnedCount = pinnedSet.size,
    )
}

/** 校验额外固定一个候选文件是否允许；返回 `null` 表示允许，否则返回中文原因提示。 */
internal fun canPinAdditional(
    currentUsedBytes: Long,
    candidate: WorkspaceFileCandidate,
    maxTotalBytes: Long = PINNED_FILES_MAX_TOTAL_BYTES,
): String? = when {
    candidate.isBinary -> "「${candidate.name}」为二进制文件，不支持固定到文本上下文"
    candidate.tooLarge -> "「${candidate.name}」大小 ${formatPinnedBytes(candidate.sizeBytes)}，超过单文件 24 KB 上限"
    currentUsedBytes + candidate.sizeBytes > maxTotalBytes ->
        "固定「${candidate.name}」后将超出 64 KB 总预算，请先取消部分已固定文件"
    else -> null
}

internal fun formatPinnedBytes(bytes: Long): String = when {
    bytes < 1024L -> "${bytes} B"
    else -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
}

private sealed interface PinnedScanUiState {
    data object Loading : PinnedScanUiState
    data class Ready(val candidates: List<WorkspaceFileCandidate>) : PinnedScanUiState
}

/**
 * Wave 6A 固定工作区文件选择器（Material 3 BottomSheet）：
 * - 在 `Dispatchers.IO` 扫描工作区文本文件与体积，展示 `已固定 X KB / 64 KB` 预算条；
 * - 支持实时搜索、勾选/取消固定，并清晰标注/拦截 `> 24 KB` 或二进制文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinnedFilesPickerSheet(
    workspaceRoot: File,
    pinnedRelPaths: List<String>,
    onTogglePin: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    var blockReason by remember { mutableStateOf<String?>(null) }

    val scanState by produceState<PinnedScanUiState>(
        initialValue = PinnedScanUiState.Loading,
        workspaceRoot.absolutePath,
        refreshTick,
    ) {
        value = PinnedScanUiState.Loading
        val list = try {
            withContext(Dispatchers.IO) { scanWorkspaceCandidates(workspaceRoot) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        value = PinnedScanUiState.Ready(list)
    }

    val candidates = (scanState as? PinnedScanUiState.Ready)?.candidates.orEmpty()
    val pinnedSet = remember(pinnedRelPaths) { pinnedRelPaths.toSet() }
    val budget = remember(candidates, pinnedRelPaths) {
        computePinnedBudget(candidates, pinnedRelPaths)
    }

    val filtered = remember(candidates, query, pinnedSet) {
        val q = query.trim()
        val base = if (q.isEmpty()) {
            candidates
        } else {
            candidates.filter {
                it.name.contains(q, ignoreCase = true) || it.relPath.contains(q, ignoreCase = true)
            }
        }
        base.sortedWith(
            compareByDescending<WorkspaceFileCandidate> { it.relPath in pinnedSet }
                .thenByDescending { it.isEligible }
                .thenBy { it.relPath.lowercase(Locale.ROOT) },
        )
    }

    // 保留已固定但工作区已被移除的孤儿路径，允许用户一键取消固定
    val missingPinned = remember(candidates, pinnedRelPaths) {
        val existing = candidates.mapTo(HashSet()) { it.relPath }
        pinnedRelPaths.filter { it !in existing }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 顶部标题行
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.PushPin,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "固定工作区文件",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = "${budget.pinnedCount} 个",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                IconButton(
                    onClick = { refreshTick++ },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新列表", modifier = Modifier.size(18.dp))
                }
            }

            // 预算进度条卡片
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "已固定 ${formatPinnedBytes(budget.usedBytes)} / 64 KB",
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                budget.isOverLimit -> MaterialTheme.colorScheme.error
                                budget.isNearLimit -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "单文件 ≤ 24 KB",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { budget.usageFraction },
                        color = when {
                            budget.isOverLimit -> MaterialTheme.colorScheme.error
                            budget.isNearLimit -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50)),
                    )
                    Text(
                        text = "固定文件会在每轮对话自动注入上下文（读取最新内容），仅支持文本与代码文件。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 拦截原因提示条
            if (blockReason != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = blockReason!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { blockReason = null },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭提示",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }

            // 搜索框
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索工作区文件…", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, "清空", Modifier.size(16.dp))
                        }
                    }
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )

            // 文件候选列表
            when (scanState) {
                PinnedScanUiState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(
                                text = "正在扫描工作区文件…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                is PinnedScanUiState.Ready -> {
                    if (filtered.isEmpty() && missingPinned.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.size(34.dp),
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = if (query.isNotBlank()) "未找到匹配「$query」的文件" else "工作区暂无可固定文件",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (missingPinned.isNotEmpty()) {
                                items(missingPinned, key = { "missing:$it" }) { rel ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                blockReason = null
                                                onTogglePin(rel)
                                            },
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        ) {
                                            Checkbox(
                                                checked = true,
                                                onCheckedChange = {
                                                    blockReason = null
                                                    onTogglePin(rel)
                                                },
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = rel,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "文件已不存在，点击移除固定",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            items(filtered, key = { it.relPath }) { item ->
                                val isPinned = item.relPath in pinnedSet
                                val disabledReason = if (isPinned) null else canPinAdditional(budget.usedBytes, item)
                                val rowAlpha = if (isPinned || disabledReason == null) 1f else 0.58f

                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isPinned) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .alpha(rowAlpha)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            if (isPinned || disabledReason == null) {
                                                blockReason = null
                                                onTogglePin(item.relPath)
                                            } else {
                                                blockReason = disabledReason
                                            }
                                        },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    ) {
                                        Checkbox(
                                            checked = isPinned,
                                            onCheckedChange = {
                                                if (isPinned || disabledReason == null) {
                                                    blockReason = null
                                                    onTogglePin(item.relPath)
                                                } else {
                                                    blockReason = disabledReason
                                                }
                                            },
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.Description,
                                            contentDescription = null,
                                            tint = if (isPinned) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = item.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isPinned) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = buildString {
                                                    if (item.relPath != item.name) {
                                                        append(item.relPath)
                                                        append(" · ")
                                                    }
                                                    append(formatPinnedBytes(item.sizeBytes))
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (item.isBinary || item.tooLarge) {
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                modifier = Modifier
                                                    .background(
                                                        MaterialTheme.colorScheme.errorContainer,
                                                        RoundedCornerShape(6.dp),
                                                    )
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = if (item.isBinary) "二进制" else ">24KB",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onErrorContainer,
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("完成")
                }
            }
        }
    }
}
