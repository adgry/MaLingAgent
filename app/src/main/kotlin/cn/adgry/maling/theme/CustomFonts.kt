package cn.adgry.maling.theme

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import java.util.Locale

/** 自定义字体仓：用户导入 ttf/otf 到 filesDir/fonts，自动保留扩展名并校验可用性 */
object CustomFonts {
    private val ALLOWED_EXTS = setOf("ttf", "otf")

    fun dir(ctx: Context): File = File(ctx.filesDir, "fonts").apply { mkdirs() }

    fun list(ctx: Context): List<String> =
        dir(ctx).listFiles { f -> f.isFile && f.extension.lowercase(Locale.US) in ALLOWED_EXTS }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            ?: emptyList()

    /** 导入字体文件（保留 .ttf/.otf 扩展名并校验字体头；失败返回 null） */
    fun import(ctx: Context, src: File, preferredName: String? = null): String? = runCatching {
        if (!src.isFile || src.length() < 12) return null
        val rawName = (preferredName?.takeIf { it.isNotBlank() } ?: src.name)
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        val extFromName = rawName.substringAfterLast('.', "").lowercase(Locale.US)
        val ext = if (extFromName in ALLOWED_EXTS) extFromName else detectFontExtension(src)
        val rawStem = if (extFromName in ALLOWED_EXTS) {
            rawName.substringBeforeLast('.')
        } else {
            rawName.substringBeforeLast('.', rawName)
        }
        val safeStem = rawStem
            .replace(Regex("[^A-Za-z0-9\\u4e00-\\u9fff._ -]"), "_")
            .trim()
            .ifBlank { "font_${System.currentTimeMillis()}" }
        val dest = File(dir(ctx), "$safeStem.$ext")
        src.copyTo(dest, overwrite = true)
        // Verify Android can parse this font before keeping it.
        val valid = runCatching { Typeface.createFromFile(dest) }.getOrNull() != null
        if (!valid) {
            dest.delete()
            return null
        }
        dest.nameWithoutExtension
    }.getOrNull()

    fun import(ctx: Context, src: File): String? = import(ctx, src, null)

    fun delete(ctx: Context, name: String): Boolean = runCatching {
        val f = findFile(ctx, name) ?: return false
        f.delete()
    }.getOrDefault(false)

    fun family(ctx: Context, name: String): FontFamily? {
        val f = findFile(ctx, name) ?: return null
        return runCatching { FontFamily(Font(f, weight = FontWeight.Normal)) }.getOrNull()
    }

    private fun findFile(ctx: Context, name: String): File? =
        dir(ctx).listFiles()?.firstOrNull {
            it.isFile && it.nameWithoutExtension == name && it.extension.lowercase(Locale.US) in ALLOWED_EXTS
        }

    private fun detectFontExtension(file: File): String = runCatching {
        val header = ByteArray(4)
        file.inputStream().use { it.read(header) }
        val tag = String(header, Charsets.US_ASCII)
        if (tag == "OTTO") "otf" else "ttf"
    }.getOrDefault("ttf")
}
