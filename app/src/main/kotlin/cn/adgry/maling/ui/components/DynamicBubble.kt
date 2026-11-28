package cn.adgry.maling.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Claude Mobile 风格暖中性石色用户消息气泡：
 * - 统一对称 `RoundedCornerShape(20.dp)`，无不对称尾巴；
 * - 干净 `15.5.sp` Sans 排版（`23.sp` 行高），内边距 `15dp × 10dp`，Light/Dark/AMOLED 均达 AAA 级对比度。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DynamicBubble(
    text: String,
    modifier: Modifier = Modifier,
    backgroundColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    onLongClick: (() -> Unit)? = null,
) {
    var lineCount by remember { mutableIntStateOf(1) }
    val shape = dynamicBubbleShape(lineCount)

    Surface(
        color = backgroundColor,
        contentColor = textColor,
        shape = shape,
        tonalElevation = 0.dp,
        modifier = if (onLongClick != null) {
            modifier
                .clip(shape)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                    onLongClick = onLongClick,
                )
        } else {
            modifier
        },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.5.sp,
                lineHeight = 23.sp,
            ),
            color = textColor,
            textAlign = TextAlign.Start,
            maxLines = maxLines,
            onTextLayout = { result -> lineCount = result.lineCount.coerceAtLeast(1) },
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
        )
    }
}

/** 保持对外签名兼容：Claude Mobile 统一对称 `20.dp` 柔和圆角（无尖角尾翼） */
fun dynamicBubbleShape(@Suppress("UNUSED_PARAMETER") lineCount: Int): RoundedCornerShape =
    RoundedCornerShape(20.dp)
