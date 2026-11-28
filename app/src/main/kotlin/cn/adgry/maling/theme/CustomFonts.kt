package cn.adgry.maling.theme

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** 自定义字体仓：用户导入 ttf/otf 到 filesDir/fonts，自动保留扩展名并校验可用性 */
object CustomFonts {
    private val ALLOWED_EXTS = setOf("ttf", "otf")

    private class CachedFontFamily(val family: FontFamily?)

    private val familyCache = ConcurrentHashMap<String, CachedFontFamily>()

    fun dir(ctx: Context): File = File(ctx.filesDir, "fonts").apply {
        if (!exists()) mkdirs()
    }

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
        val importedName = dest.nameWithoutExtension
        familyCache.remove(importedName)
        importedName
    }.getOrNull()

    fun import(ctx: Context, src: File): String? = import(ctx, src, null)

    fun delete(ctx: Context, name: String): Boolean {
        val key = name.trim()
        familyCache.remove(key)
        return runCatching {
            val f = findFile(ctx, key) ?: return false
            f.delete()
        }.getOrDefault(false)
    }

    fun family(ctx: Context, name: String): FontFamily? {
        val key = name.trim()
        if (key.isEmpty()) return null
        familyCache[key]?.let { return it.family }
        val loaded = findFile(ctx, key)?.let { f ->
            runCatching { FontFamily(Font(f, weight = FontWeight.Normal)) }.getOrNull()
        }
        familyCache[key] = CachedFontFamily(loaded)
        return loaded
    }

    fun clearCache() {
        familyCache.clear()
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
