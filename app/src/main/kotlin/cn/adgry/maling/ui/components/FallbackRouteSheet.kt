package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.data.FallbackRoute
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.util.Haptics

/**
 * W10-3 自动故障转移备用线路配置抽屉（Material 3 `ModalBottomSheet`，高对比 Light / Dark / AMOLED）：
 * - 支持新增 `(provider, model)` 备用线路、上下调整优先级、删除线路；
 * - 全程草稿态编辑，点击「保存线路」才提交（点取消/下滑不修改原配置）；
 * - 主线路仅在首包输出前（0 token）遇 429 / 5xx / 网络异常时才自动按序切换，避免重复计费。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FallbackRouteSheet(
    providers: List<ProviderConfig>,
    fallbackRoutes: List<FallbackRoute>,
    onSaveRoutes: (List<FallbackRoute>) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    var draftRoutes by remember(fallbackRoutes) {
        mutableStateOf(fallbackRoutes.distinctBy { it.providerId to it.modelId })
    }
    var showAddDialog by remember { mutableStateOf(false) }

    val providerById = remember(providers) { providers.associateBy { it.id } }
    val hasSelectableModels = remember(providers) {
        providers.any { it.enabled && chatModelsOf(it).isNotEmpty() }
    }

    if (!showAddDialog) {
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 标题栏 + 添加按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.SwapHoriz,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "自动故障转移线路",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "已配置 ${draftRoutes.size} 条备用线路 · 按顺序自动接管",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(
                    enabled = hasSelectableModels,
                    onClick = {
                        Haptics.tick(view)
                        showAddDialog = true
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加线路", style = MaterialTheme.typography.labelMedium)
                }
            }

            // 零 token 故障转移说明条
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "当主模型在首包返回前（0 token）遇到 429 限流、5xx 网关错误或网络超时，引擎将自动按序切换至下列备用线路无缝续答；若正文已开始流式输出则不会重复重发。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            // 备用线路列表（非嵌套滚动，避免手势冲突）
            if (draftRoutes.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = "尚未配置备用线路",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (hasSelectableModels) {
                                "建议添加 1–3 个不同中转或官方渠道的备用聊天模型，中转波动时自动无感切换。"
                            } else {
                                "请先在「提供商」页启用至少一个包含聊天模型的 API 提供商。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = draftRoutes,
                        key = { _, r -> "${r.providerId}_${r.modelId}" },
                    ) { idx, route ->
                        val provider = providerById[route.providerId]
                        val warningLabel = when {
                            provider == null -> "提供商已删除"
                            !provider.enabled -> "提供商已停用"
                            route.modelId !in provider.enabledModels && route.modelId !in provider.models -> "模型未在列表"
                            else -> null
                        }
                        FallbackRouteItemCard(
                            index = idx,
                            total = draftRoutes.size,
                            route = route,
                            provider = provider,
                            warningLabel = warningLabel,
                            onMoveUp = {
                                Haptics.tick(view)
                                draftRoutes = moveFallbackRoute(draftRoutes, idx, -1)
                            },
                            onMoveDown = {
                                Haptics.tick(view)
                                draftRoutes = moveFallbackRoute(draftRoutes, idx, +1)
                            },
                            onDelete = {
                                Haptics.tick(view)
                                draftRoutes = removeFallbackRouteAt(draftRoutes, idx)
                            },
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // 底部保存 / 取消按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("取消")
                }
                Button(
                    onClick = {
                        Haptics.confirm(view)
                        onSaveRoutes(draftRoutes)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("保存线路")
                }
            }
        }
    }
    }

    if (showAddDialog) {
        AddFallbackRouteDialog(
            providers = providers,
            existingRoutes = draftRoutes,
            onAdd = { route ->
                Haptics.confirm(view)
                draftRoutes = addFallbackRouteUnique(draftRoutes, route)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false },
        )
    }
}

@Composable
private fun FallbackRouteItemCard(
    index: Int,
    total: Int,
    route: FallbackRoute,
    provider: ProviderConfig?,
    warningLabel: String?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = "#${index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }

                ModelLogo(route.modelId, 28.dp)

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = route.modelId,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = provider?.name?.ifBlank { provider.baseUrl } ?: "未知提供商 (${route.providerId.take(8)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (warningLabel != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = warningLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        enabled = index > 0,
                        onClick = onMoveUp,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Filled.ArrowUpward,
                            contentDescription = "上移",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        enabled = index < total - 1,
                        onClick = onMoveDown,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Filled.ArrowDownward,
                            contentDescription = "下移",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "移除线路",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddFallbackRouteDialog(
    providers: List<ProviderConfig>,
    existingRoutes: List<FallbackRoute>,
    onAdd: (FallbackRoute) -> Unit,
    onDismiss: () -> Unit,
) {
    val eligibleProviders = remember(providers) {
        providers.filter { it.enabled && chatModelsOf(it).isNotEmpty() }
    }
    var selectedProviderId by remember(eligibleProviders) {
        mutableStateOf(eligibleProviders.firstOrNull()?.id.orEmpty())
    }
    val selectedProvider = eligibleProviders.firstOrNull { it.id == selectedProviderId }
        ?: eligibleProviders.firstOrNull()
    val availableModels = remember(selectedProvider) {
        selectedProvider?.let(::chatModelsOf).orEmpty()
    }
    var modelQuery by remember(selectedProvider?.id) { mutableStateOf("") }
    val filteredModels = remember(availableModels, modelQuery) {
        val q = modelQuery.trim()
        if (q.isEmpty()) availableModels
        else availableModels.filter { it.contains(q, ignoreCase = true) }
    }
    var selectedModel by remember(selectedProvider?.id, availableModels) {
        val firstUnused = availableModels.firstOrNull { m ->
            existingRoutes.none { it.providerId == selectedProvider?.id && it.modelId == m }
        }
        mutableStateOf(firstUnused ?: availableModels.firstOrNull().orEmpty())
    }
    LaunchedEffect(selectedProvider?.id, filteredModels) {
        if (selectedModel !in filteredModels) {
            val firstUnused = filteredModels.firstOrNull { m ->
                existingRoutes.none { it.providerId == selectedProvider?.id && it.modelId == m }
            }
            selectedModel = firstUnused ?: filteredModels.firstOrNull().orEmpty()
        }
    }
    val selectedInFiltered = selectedModel.isNotBlank() && selectedModel in filteredModels
    val isDuplicate = selectedProvider != null && selectedInFiltered && existingRoutes.any {
        it.providerId == selectedProvider.id && it.modelId == selectedModel
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加备用线路") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (eligibleProviders.isEmpty()) {
                    Text(
                        text = "暂无可用的已启用提供商或聊天模型，请先在提供商页添加并启用模型。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = "1. 选择提供商",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        eligibleProviders.forEach { p ->
                            FilterChip(
                                selected = p.id == selectedProvider?.id,
                                onClick = { selectedProviderId = p.id },
                                label = {
                                    Text(
                                        text = p.name.ifBlank { p.baseUrl },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }

                    Text(
                        text = "2. 选择备用模型",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (availableModels.size > 6) {
                        OutlinedTextField(
                            value = modelQuery,
                            onValueChange = { modelQuery = it },
                            placeholder = { Text("筛选模型…") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            trailingIcon = {
                                if (modelQuery.isNotEmpty()) {
                                    IconButton(onClick = { modelQuery = "" }) {
                                        Icon(Icons.Filled.Close, contentDescription = "清除", modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (filteredModels.isEmpty()) {
                        Text(
                            text = "没有匹配的聊天模型",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            filteredModels.take(40).forEach { model ->
                                val alreadyInList = selectedProvider != null && existingRoutes.any {
                                    it.providerId == selectedProvider.id && it.modelId == model
                                }
                                val picked = model == selectedModel
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (picked) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    border = BorderStroke(
                                        width = if (picked) 1.dp else 0.5.dp,
                                        color = if (picked) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                        },
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedModel = model },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = model,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (picked) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (alreadyInList) {
                                            Text(
                                                text = "已添加",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (picked) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        } else if (picked) {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (filteredModels.size > 40) {
                                Text(
                                    text = "仅显示前 40 / ${filteredModels.size} 个模型，请输入关键字缩小范围",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (isDuplicate) {
                        Text(
                            text = "该提供商与模型组合已在备用线路列表中",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedProvider != null && selectedInFiltered && !isDuplicate,
                onClick = {
                    val p = selectedProvider ?: return@Button
                    if (selectedModel !in filteredModels) return@Button
                    onAdd(FallbackRoute(providerId = p.id, modelId = selectedModel))
                },
            ) {
                Text("添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun chatModelsOf(provider: ProviderConfig): List<String> {
    val enabledChat = provider.enabledModels.filter { ModelRegistry.isChatModel(it) }
    if (enabledChat.isNotEmpty()) return enabledChat
    return provider.models.filter { ModelRegistry.isChatModel(it) }
}

/** 纯函数：安全上下移动备用线路优先级 */
internal fun moveFallbackRoute(routes: List<FallbackRoute>, index: Int, delta: Int): List<FallbackRoute> {
    val target = index + delta
    if (index !in routes.indices || target !in routes.indices || index == target) return routes
    val mutable = routes.toMutableList()
    val item = mutable.removeAt(index)
    mutable.add(target, item)
    return mutable
}

/** 纯函数：按 (providerId, modelId) 去重追加备用线路 */
internal fun addFallbackRouteUnique(routes: List<FallbackRoute>, candidate: FallbackRoute): List<FallbackRoute> {
    if (candidate.providerId.isBlank() || candidate.modelId.isBlank()) return routes
    if (routes.any { it.providerId == candidate.providerId && it.modelId == candidate.modelId }) return routes
    return routes + candidate
}

/** 纯函数：安全移除指定索引处的备用线路 */
internal fun removeFallbackRouteAt(routes: List<FallbackRoute>, index: Int): List<FallbackRoute> {
    if (index !in routes.indices) return routes
    return routes.filterIndexed { i, _ -> i != index }
}
