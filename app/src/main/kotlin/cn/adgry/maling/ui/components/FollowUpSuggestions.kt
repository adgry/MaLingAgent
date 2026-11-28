package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.util.Haptics

/**
 * 零外部请求的本地启发式追问建议引擎：
 * 根据本轮助手回复类型（文件变更 / 代码块 / Markdown 表格 / 联网来源 / 常规正文）
 * 生成 3 条精炼中文后续建议，供聊天流尾部轻胶囊一键发送或长按预填。
 */
object FollowUpSuggestionEngine {

    private val MARKDOWN_TABLE_SEP_REGEX = Regex("""(?m)^\s*\|?\s*:?-{3,}:?\s*(?:\|\s*:?-{3,}:?\s*)+\|?\s*$""")

    fun suggest(
        turn: ChatRenderItem.AssistantTurn,
        hasFileChanges: Boolean,
        hasWebSources: Boolean,
    ): List<String> {
        val text = turn.anchorMessage.content.trim()
        if (!hasFileChanges && !hasWebSources && text.isEmpty()) {
            return emptyList()
        }
        return when {
            hasFileChanges -> listOf(
                "帮我补充对应的单元测试",
                "检查这些修改有没有边界漏洞",
                "用表格总结刚才的改动点",
            )
            text.contains("```") -> listOf(
                "逐行解释核心实现逻辑",
                "帮我优化性能和边界处理",
                "补充完整可运行的测试用例",
            )
            text.contains('|') && MARKDOWN_TABLE_SEP_REGEX.containsMatchIn(text) -> listOf(
                "基于表格给出最终推荐结论",
                "按性价比再补充一列对比",
                "转成简短的执行清单",
            )
            hasWebSources -> listOf(
                "对比各来源的核心差异",
                "整理成一页可执行要点",
                "还有哪些需要注意的最新风险？",
            )
            else -> listOf(
                "举一个具体示例说明",
                "精简成 3 条核心要点",
                "下一步建议先做什么？",
            )
        }
    }
}

/**
 * Claude 风格的横向追问建议胶囊行：
 * - 单击直接发送；
 * - 长按预填至输入框供二次微调；
 * - 末尾 `×` 轻按隐藏本轮建议。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClaudeFollowUpChipsRow(
    suggestions: List<String>,
    onSend: (String) -> Unit,
    onPrefill: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (suggestions.isEmpty()) return

    val view = LocalView.current
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val chipBg = if (isAmoled) Color(0xFF10100F) else MaterialTheme.colorScheme.surfaceContainerLow
    val chipBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)

    LazyRow(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
    ) {
        items(suggestions, key = { it }) { item ->
            Surface(
                color = chipBg,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(0.5.dp, chipBorder),
                tonalElevation = 0.dp,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .combinedClickable(
                        onClick = {
                            Haptics.tick(view)
                            onSend(item)
                        },
                        onLongClick = {
                            Haptics.longPress(view)
                            onPrefill(item)
                        },
                    ),
            ) {
                Text(
                    text = item,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }

        item(key = "dismiss-followups") {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable {
                        Haptics.tick(view)
                        onDismiss()
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "隐藏追问建议",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}
