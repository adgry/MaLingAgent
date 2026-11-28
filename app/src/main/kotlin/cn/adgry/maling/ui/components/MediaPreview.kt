package cn.adgry.maling.ui.components

import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cn.adgry.maling.tools.BuiltinTools
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 工具结果中由 image_generate / video_status 写入的 FILE: 行所指的媒体文件 */
private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp")
private val VIDEO_EXT = setOf("mp4", "webm")
private val MEDIA_EXT = IMAGE_EXT + VIDEO_EXT
private const val FILE_LINE_MARKER = "FILE:"

/**
 * 解析 FILE: 行，仅保留工作区 generated 目录内真实存在的媒体文件。
 * 含 `canonicalFile` / `isFile` 磁盘 IO，调用方必须在后台线程执行。
 */
fun parseMediaFiles(result: String?, workspaceRoot: File? = null): List<File> {
    if (result.isNullOrBlank() || !result.contains(FILE_LINE_MARKER)) return emptyList()
    val root = workspaceRoot ?: runCatching { BuiltinTools.workspaceRoot() }.getOrNull() ?: return emptyList()
    val dir = runCatching { File(root, "generated").canonicalFile }.getOrNull() ?: return emptyList()
    val prefix = dir.path + File.separator
    return result.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith(FILE_LINE_MARKER) }
        .map { it.removePrefix(FILE_LINE_MARKER).trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { rel ->
            runCatching { File(root, rel).canonicalFile }.getOrNull()
        }
        .filter { f ->
            f.path.startsWith(prefix) &&
                f.extension.lowercase(Locale.ROOT) in MEDIA_EXT &&
                runCatching { f.isFile }.getOrDefault(false)
        }
        .take(8)
        .toList()
}

/**
 * 生图/视频工具结果媒体直出预览：FILE: 行解析与越界/存在性校验全部在 `Dispatchers.IO` 执行，组合阶段零同步磁盘 IO。
 */
@Composable
fun MediaPreview(
    result: String?,
    modifier: Modifier = Modifier,
    workspaceRoot: File? = null,
) {
    val files by produceState<List<File>>(
        initialValue = emptyList(),
        result,
        workspaceRoot,
    ) {
        if (result.isNullOrBlank() || !result.contains(FILE_LINE_MARKER)) {
            value = emptyList()
            return@produceState
        }
        value = try {
            withContext(Dispatchers.IO) { parseMediaFiles(result, workspaceRoot) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }
    if (files.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { f ->
            if (f.extension.lowercase(Locale.ROOT) in VIDEO_EXT) VideoPreview(f) else ImagePreview(f)
        }
    }
}

@Composable
private fun ImagePreview(file: File) {
    AsyncImage(
        model = file,
        contentDescription = file.name,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun VideoPreview(file: File) {
    AndroidView(
        factory = { ctx ->
            VideoView(ctx).apply {
                setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                setVideoPath(file.absolutePath)
                // 先显示首帧，由用户点击控制条播放
                seekTo(1)
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp).clip(RoundedCornerShape(12.dp)),
    )
}
