package cn.adgry.maling.ui.components

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_VISIBLE_STRIP_PILLS = 3

/**
 * Claude Mobile 风格网页参考来源横向胶囊条（100% 离线，零外部 Favicon CDN）：
 * - 展示最多 3 个带确定性首字母暖色圆标的域名胶囊（轻点直达网页）；
 * - 末尾附 `+N 个来源 ›` / `N 个来源 ›` 胶囊，轻点打开 [WebSourcesSheet] 查看完整标题、摘要并一键复制/跳转。
 */
@Composable
fun ClaudeWebSourcesStrip(
    sources: List<WebSource>,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return

    var showSheet by remember(sources) { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val visiblePills = remember(sources) { sources.take(MAX_VISIBLE_STRIP_PILLS) }
    val remaining = (sources.size - visiblePills.size).coerceAtLeast(0)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
    ) {
        visiblePills.forEach { src ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onOpenUrl(src.url) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                ) {
                    HostMonogramCircle(host = src.host, isDark = isDark)
                    Text(
                        text = src.host,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 132.dp),
                    )
                }
            }
        }

        val summaryLabel = if (remaining > 0) "+$remaining 个来源" else "${sources.size} 个来源"
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable { showSheet = true },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            ) {
                Text(
                    text = summaryLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "查看全部来源",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }

    if (showSheet) {
        WebSourcesSheet(
            sources = sources,
            isDark = isDark,
            onOpenUrl = onOpenUrl,
            onDismiss = { showSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebSourcesSheet(
    sources: List<WebSource>,
    isDark: Boolean,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboard.current
    val hostView = LocalView.current
    val scope = rememberCoroutineScope()
    val codeFont = LocalCodeFontFamily.current
    val editorialFont = LocalEditorialFontFamily.current
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val sheetContainerColor = if (isAmoled) Color(0xFF121210) else MaterialTheme.colorScheme.surfaceContainerLow
    var copiedNotice by remember { mutableStateOf<String?>(null) }

    fun dismissThenOpen(url: String) {
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                onDismiss()
            }
            onOpenUrl(url)
        }
    }

    LaunchedEffect(copiedNotice) {
        if (copiedNotice != null) {
            delay(2000L)
            copiedNotice = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetContainerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "参考来源 (${sources.size})",
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = editorialFont),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            if (copiedNotice != null) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = copiedNotice.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = sources, key = { "${it.index}:${it.url}" }) { src ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { dismissThenOpen(src.url) },
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "[${src.index}]",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = codeFont,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Spacer(Modifier.width(6.dp))
                                HostMonogramCircle(host = src.host, isDark = isDark)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = src.host,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            clipboard.setClipEntry(
                                                ClipEntry(ClipData.newPlainText("url", src.url)),
                                            )
                                            Haptics.tick(hostView)
                                            copiedNotice = "已复制链接：${src.host}"
                                        }
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentCopy,
                                        contentDescription = "复制链接",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { dismissThenOpen(src.url) },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = "浏览器打开",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = src.title.ifBlank { src.host },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    lineHeight = 20.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            if (src.snippet.isNotBlank()) {
                                Text(
                                    text = src.snippet,
                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.5.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HostMonogramCircle(host: String, isDark: Boolean) {
    val initial = host.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "W"
    val (bg, fg) = warmHostMonogramColors(host, isDark)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(bg),
    ) {
        Text(
            text = initial,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 11.sp,
            ),
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private val WARM_MONOGRAM_LIGHT = listOf(
    Color(0xFFF3E2D8) to Color(0xFF8C3B20), // 暖赤陶
    Color(0xFFEDE6D6) to Color(0xFF6B5324), // 羊皮金
    Color(0xFFE1ECE4) to Color(0xFF285C3A), // 鼠尾草绿
    Color(0xFFE3E8F0) to Color(0xFF2C4D75), // 温润石板蓝
    Color(0xFFECE2EE) to Color(0xFF633B6B), // 干枯玫瑰紫
    Color(0xFFF1E3DF) to Color(0xFF7D3434), // 陶红
)

private val WARM_MONOGRAM_DARK = listOf(
    Color(0xFF4A2E23) to Color(0xFFF5BFA8),
    Color(0xFF433924) to Color(0xFFE7D09B),
    Color(0xFF253B2D) to Color(0xFFAAD8B9),
    Color(0xFF273445) to Color(0xFFB3CCE8),
    Color(0xFF3E2D42) to Color(0xFFDABCE0),
    Color(0xFF462B2B) to Color(0xFFF0B8B8),
)

private fun warmHostMonogramColors(host: String, isDark: Boolean): Pair<Color, Color> {
    val palette = if (isDark) WARM_MONOGRAM_DARK else WARM_MONOGRAM_LIGHT
    val idx = (host.hashCode() and Int.MAX_VALUE) % palette.size
    return palette[idx]
}
