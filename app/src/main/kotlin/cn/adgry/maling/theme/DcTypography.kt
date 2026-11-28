package cn.adgry.maling.theme

import android.content.Context
import android.graphics.Typeface
import androidx.compose.material3.Typography
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import cn.adgry.maling.R
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Google Sans Flex 变量字体（UI 无衬线）+ Anthropic Serif（编辑体回复）+ JetBrains Mono（代码）三轨字体体系 */
object FlexFonts {
    val GoogleSansFlex = FontFamily(
        Font(R.font.google_sans_flex, weight = FontWeight.Normal),
        Font(R.font.google_sans_flex, weight = FontWeight.Medium),
        Font(R.font.google_sans_flex, weight = FontWeight.SemiBold),
        Font(R.font.google_sans_flex, weight = FontWeight.Bold),
    )
    val JetBrainsMono = FontFamily(
        Font(R.font.jetbrains_mono, weight = FontWeight.Normal),
        Font(R.font.jetbrains_mono, weight = FontWeight.Medium),
        Font(R.font.jetbrains_mono, weight = FontWeight.SemiBold),
    )
    val System = FontFamily.Default

    val AnthropicSerif by lazy { FontFamily(Font(R.font.anthropic_serif)) }
    val OplusSerif by lazy { FontFamily(Font(R.font.oplus_serif)) }

    fun byId(id: String): FontFamily = when {
        id.startsWith("custom:") -> cn.adgry.maling.tools.BuiltinTools.appContext()
            ?.let { CustomFonts.family(it, id.removePrefix("custom:")) } ?: System
        id == "gsf" -> GoogleSansFlex
        id == "mono" -> JetBrainsMono
        id == "serif" -> FontFamily.Serif
        id == "anthropic" -> AnthropicSerif
        id == "oplus" -> OplusSerif
        else -> System
    }
}

/** Editorial Serif font family for AI prose, Empty Home greeting, and sidebar wordmark. */
val LocalEditorialFontFamily = staticCompositionLocalOf<FontFamily> { FlexFonts.AnthropicSerif }

/** Dedicated monospace font family (JetBrains Mono) for code blocks and telemetry. */
val LocalCodeFontFamily = staticCompositionLocalOf<FontFamily> { FlexFonts.JetBrainsMono }

private class CachedNativeTypeface(val typeface: Typeface?)

private val nativeTypefaceCache = ConcurrentHashMap<String, CachedNativeTypeface>()
private val CUSTOM_FONT_EXTS = setOf("ttf", "otf")

internal fun peekNativeFontTypeface(fontKey: String): Typeface? =
    nativeTypefaceCache[fontKey.trim()]?.typeface

internal fun isNativeFontTypefaceCached(fontKey: String): Boolean =
    nativeTypefaceCache.containsKey(fontKey.trim())

/**
 * Drops cached native [Typeface]s so imported / deleted / restored fonts take effect without a process restart.
 * Clears every entry when [fontKey] is null (bundled fonts re-resolve cheaply via `ResourcesCompat`'s own cache).
 */
internal fun invalidateNativeFontCache(fontKey: String? = null) {
    if (fontKey == null) {
        nativeTypefaceCache.clear()
    } else {
        nativeTypefaceCache.remove(fontKey.trim())
    }
}

internal fun isCustomFontKey(fontKey: String): Boolean = fontKey.trim().startsWith("custom:")

/**
 * Main-thread-safe Compose [FontFamily] lookup: bundled fonts resolve instantly, `custom:*` only from the in-memory
 * cache (never lists `filesDir/fonts` during composition), falling back to [fallback] until loaded off-main.
 */
internal fun peekFontFamily(fontKey: String, fallback: FontFamily): FontFamily {
    val key = fontKey.trim()
    if (!isCustomFontKey(key)) return FlexFonts.byId(key)
    return CustomFonts.peekFamily(key.removePrefix("custom:")) ?: fallback
}

/** Blocking [FontFamily] resolution (may touch disk for `custom:*`); call from `Dispatchers.IO`. */
internal fun loadFontFamilyBlocking(context: Context, fontKey: String, fallback: FontFamily): FontFamily {
    val key = fontKey.trim()
    if (!isCustomFontKey(key)) return FlexFonts.byId(key)
    return CustomFonts.family(context.applicationContext, key.removePrefix("custom:")) ?: fallback
}

/**
 * Thread-safe cached Android native [Typeface] loader bridging bundled `res/font/` assets and
 * user-imported custom fonts into Android `TextView` / `Markwon` spans without repeated disk I/O.
 */
fun resolveNativeFontTypeface(context: Context, fontKey: String): Typeface? {
    val key = fontKey.trim()
    if (key.isEmpty()) return Typeface.DEFAULT
    nativeTypefaceCache[key]?.let { return it.typeface }
    val appCtx = context.applicationContext
    val loaded: Typeface? = when {
        key.startsWith("custom:") -> {
            val customName = key.removePrefix("custom:").trim()
            if (customName.isEmpty()) {
                null
            } else {
                val fontFile = runCatching {
                    CustomFonts.dir(appCtx).listFiles()?.firstOrNull { f ->
                        f.isFile &&
                            !f.name.startsWith(".") &&
                            f.nameWithoutExtension == customName &&
                            f.extension.lowercase(Locale.US) in CUSTOM_FONT_EXTS
                    }
                }.getOrNull()
                fontFile?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
            }
        }
        key == "anthropic" ->
            runCatching { ResourcesCompat.getFont(appCtx, R.font.anthropic_serif) }.getOrNull()
                ?: Typeface.SERIF
        key == "oplus" ->
            runCatching { ResourcesCompat.getFont(appCtx, R.font.oplus_serif) }.getOrNull()
                ?: Typeface.SERIF
        key == "gsf" ->
            runCatching { ResourcesCompat.getFont(appCtx, R.font.google_sans_flex) }.getOrNull()
                ?: Typeface.SANS_SERIF
        key == "mono" ->
            runCatching { ResourcesCompat.getFont(appCtx, R.font.jetbrains_mono) }.getOrNull()
                ?: Typeface.MONOSPACE
        key == "serif" -> Typeface.SERIF
        key == "system" -> Typeface.DEFAULT
        else -> Typeface.DEFAULT
    }
    // Never pin `custom:*` misses: a font imported / restored later must resolve on the next attempt.
    if (loaded != null || !key.startsWith("custom:")) {
        nativeTypefaceCache[key] = CachedNativeTypeface(loaded)
    }
    return loaded
}

private fun uiTextStyle(size: Int, weight: FontWeight, family: FontFamily): TextStyle = TextStyle(
    fontFamily = family,
    fontSize = size.sp,
    fontWeight = weight,
)

/**
 * M3 UI 排版：保持全部界面元素（顶栏、输入框、用户气泡、思考时间线、设置、侧边栏）为干净 UI 字体 (`appFont`)；
 * `chatFont` 独立通过 [LocalEditorialFontFamily] 与 `LocalMarkdownTypeface` 专供 AI 编辑体正文与空态问候。
 */
fun dcTypography(
    appFont: String = "gsf",
    @Suppress("UNUSED_PARAMETER") chatFont: String = "anthropic",
): Typography = dcTypographyFor(FlexFonts.byId(appFont))

/** Builds the UI-Sans M3 [Typography] for an already-resolved [appFamily] (no disk I/O). */
internal fun dcTypographyFor(appFamily: FontFamily): Typography {
    return Typography(
        displaySmall = uiTextStyle(36, FontWeight.Normal, appFamily),
        headlineLarge = uiTextStyle(32, FontWeight.Normal, appFamily),
        headlineMedium = uiTextStyle(28, FontWeight.Normal, appFamily),
        headlineSmall = uiTextStyle(24, FontWeight.Normal, appFamily),
        titleLarge = uiTextStyle(22, FontWeight.Normal, appFamily),
        titleMedium = uiTextStyle(16, FontWeight.Medium, appFamily),
        titleSmall = uiTextStyle(14, FontWeight.Medium, appFamily),
        bodyLarge = uiTextStyle(16, FontWeight.Normal, appFamily),
        bodyMedium = uiTextStyle(14, FontWeight.Normal, appFamily),
        bodySmall = uiTextStyle(12, FontWeight.Normal, appFamily),
        labelLarge = uiTextStyle(14, FontWeight.Medium, appFamily),
        labelMedium = uiTextStyle(12, FontWeight.Medium, appFamily),
        labelSmall = uiTextStyle(11, FontWeight.Medium, appFamily),
    )
}
