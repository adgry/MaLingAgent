package cn.adgry.maling.theme

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** 自定义字体仓：用户导入 ttf/otf 到 filesDir/fonts，自动保留扩展名并校验可用性 */
object CustomFonts {
    private val ALLOWED_EXTS = setOf("ttf", "otf")

    /** Only successfully loaded families are cached; misses are never pinned so later imports/restores take effect. */
    private val familyCache = ConcurrentHashMap<String, FontFamily>()

    private val _cacheVersion = MutableStateFlow(0)

    /** Bumped whenever fonts are imported, deleted, restored or caches are cleared; observed by `DcTheme`. */
    val cacheVersion: StateFlow<Int> = _cacheVersion.asStateFlow()

    fun dir(ctx: Context): File = File(ctx.filesDir, "fonts").apply {
        if (!exists()) mkdirs()
    }

    private fun isFontFile(f: File): Boolean =
        f.isFile && !f.name.startsWith(".") && f.extension.lowercase(Locale.US) in ALLOWED_EXTS

    fun list(ctx: Context): List<String> =
        dir(ctx).listFiles { f -> isFontFile(f) }
            ?.map { it.nameWithoutExtension }
            ?.distinct()
            ?.sorted()
            ?: emptyList()

    /** 导入字体文件（保留 .ttf/.otf 扩展名并校验字体头；失败返回 null） */
    fun import(ctx: Context, src: File, preferredName: String? = null): String? {
        val imported = runCatching { importInternal(ctx, src, preferredName) }.getOrNull()
        if (imported != null) clearCache()
        return imported
    }

    fun import(ctx: Context, src: File): String? = import(ctx, src, null)

    private fun importInternal(ctx: Context, src: File, preferredName: String?): String? {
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
            .trimStart('.')
            .ifBlank { "font_${System.currentTimeMillis()}" }
        val fontDir = dir(ctx)
        // Stage into a hidden temp file first so an invalid upload never clobbers an existing working font.
        val staging = File(fontDir, ".import_${System.nanoTime()}.$ext")
        try {
            src.copyTo(staging, overwrite = true)
            val valid = runCatching { Typeface.createFromFile(staging) }.getOrNull() != null
            if (!valid) return null
            // Remove stale siblings sharing the same stem (e.g. old `.otf` when importing `.ttf`).
            fontDir.listFiles()?.forEach { f ->
                if (isFontFile(f) && f.nameWithoutExtension == safeStem) f.delete()
            }
            val dest = File(fontDir, "$safeStem.$ext")
            if (!staging.renameTo(dest)) {
                staging.copyTo(dest, overwrite = true)
            }
            return dest.nameWithoutExtension
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    fun delete(ctx: Context, name: String): Boolean {
        val key = name.trim()
        if (key.isEmpty()) return false
        val deleted = runCatching {
            dir(ctx).listFiles()
                ?.filter { isFontFile(it) && it.nameWithoutExtension == key }
                .orEmpty()
                .map { it.delete() }
                .any { it }
        }.getOrDefault(false)
        clearCache()
        return deleted
    }

    /** Blocking lookup (may list `filesDir/fonts`); call off the main thread. */
    fun family(ctx: Context, name: String): FontFamily? {
        val key = name.trim()
        if (key.isEmpty()) return null
        familyCache[key]?.let { return it }
        val loaded = findFile(ctx, key)?.let { f ->
            runCatching { FontFamily(Font(f, weight = FontWeight.Normal)) }.getOrNull()
        } ?: return null
        familyCache[key] = loaded
        return loaded
    }

    /** Main-thread-safe in-memory lookup that never touches disk. */
    fun peekFamily(name: String): FontFamily? = familyCache[name.trim()]

    /** Clears Compose + native Typeface caches and notifies observers (import / delete / backup restore). */
    fun clearCache() {
        familyCache.clear()
        invalidateNativeFontCache()
        _cacheVersion.update { it + 1 }
    }

    private fun findFile(ctx: Context, name: String): File? =
        dir(ctx).listFiles()?.firstOrNull { isFontFile(it) && it.nameWithoutExtension == name }

    private fun detectFontExtension(file: File): String = runCatching {
        val header = ByteArray(4)
        file.inputStream().use { it.read(header) }
        val tag = String(header, Charsets.US_ASCII)
        if (tag == "OTTO") "otf" else "ttf"
    }.getOrDefault("ttf")
}
