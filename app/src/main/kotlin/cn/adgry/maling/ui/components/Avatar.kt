package cn.adgry.maling.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 头像渲染：自定义图片（filesDir/avatars/，圆形裁剪 + 后台存在性检查）→ 回退首字圆标 */
@Composable
fun Avatar(
    name: String,
    avatarFile: String,
    defaultColor: Color,
    defaultIcon: ImageVector? = null,
    size: Dp = 32.dp,
) {
    val ctx = LocalContext.current
    val resolvedFile by produceState<File?>(initialValue = null, avatarFile, ctx) {
        value = if (avatarFile.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                File(File(ctx.filesDir, "avatars"), avatarFile).takeIf { it.isFile }
            }
        }
    }
    val file = resolvedFile
    if (file != null) {
        AsyncImage(
            model = file,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
        )
    } else {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(defaultColor),
            contentAlignment = Alignment.Center,
        ) {
            if (defaultIcon != null) {
                Icon(defaultIcon, name, Modifier.size(size / 1.8f), tint = Color.White)
            } else {
                Text(
                    name.firstOrNull()?.toString() ?: "?",
                    style = TextStyle(fontSize = TextUnit(size.value * 0.45f, TextUnitType.Sp)),
                    color = Color.White,
                )
            }
        }
    }
}
