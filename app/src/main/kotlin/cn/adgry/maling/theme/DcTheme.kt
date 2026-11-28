package cn.adgry.maling.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Typeface
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import cn.adgry.maling.m3l.LocalMarkdownMonoTypeface
import cn.adgry.maling.m3l.LocalMarkdownTypeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ColorMode { SYSTEM, LIGHT, DARK }

data class ThemePrefs(
    val presetId2: String = "claude",
    val colorMode: ColorMode = ColorMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val amoled: Boolean = false,
    val appFont: String = "gsf",        // gsf | system | ...
    val chatFont: String = "anthropic", // anthropic | oplus | gsf | serif | mono | system | custom:*
)

private val AMOLED_BG = Color(0xFF000000)

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findHostActivity()
    else -> null
}

/** 统一圆角体系：卡片、输入框、对话框、芯片共用同一组半径 */
val DcShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun DcTheme(
    prefs: ThemePrefs,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val appCtx = remember(context) { context.applicationContext }
    val darkTheme = when (prefs.colorMode) {
        ColorMode.SYSTEM -> isSystemInDarkTheme()
        ColorMode.LIGHT -> false
        ColorMode.DARK -> true
    }
    val base: ColorScheme = if (prefs.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        findPresetTheme(prefs.presetId2).scheme(darkTheme)
    }
    val scheme = if (darkTheme && prefs.amoled) {
        base.copy(
            background = AMOLED_BG,
            surface = AMOLED_BG,
            surfaceDim = AMOLED_BG,
            surfaceContainerLowest = Color(0xFF141412),
            surfaceContainerLow = Color(0xFF0A0A09),
            surfaceContainer = Color(0xFF121210),
            surfaceContainerHigh = Color(0xFF1A1A18),
            surfaceContainerHighest = Color(0xFF242420),
            outlineVariant = Color(0xFF2C2B28),
            onSurfaceVariant = if (base.onSurfaceVariant.luminance() < 0.45f) Color(0xFFA8A69E) else base.onSurfaceVariant,
        )
    } else base

    // Bumped on font import / delete / backup restore so same-name overwrites re-resolve without a restart.
    val fontCacheVer by CustomFonts.cacheVersion.collectAsState()

    // `custom:*` families resolve on Dispatchers.IO; composition only peeks the in-memory cache (zero Main-thread disk I/O).
    val appFontFamily by produceState(
        peekFontFamily(prefs.appFont, FlexFonts.GoogleSansFlex),
        appCtx,
        prefs.appFont,
        fontCacheVer,
    ) {
        value = if (isCustomFontKey(prefs.appFont)) {
            withContext(Dispatchers.IO) {
                loadFontFamilyBlocking(appCtx, prefs.appFont, FlexFonts.GoogleSansFlex)
            }
        } else {
            FlexFonts.byId(prefs.appFont)
        }
    }
    val editorialFontFamily by produceState(
        peekFontFamily(prefs.chatFont, FlexFonts.AnthropicSerif),
        appCtx,
        prefs.chatFont,
        fontCacheVer,
    ) {
        value = if (isCustomFontKey(prefs.chatFont)) {
            withContext(Dispatchers.IO) {
                loadFontFamilyBlocking(appCtx, prefs.chatFont, FlexFonts.AnthropicSerif)
            }
        } else {
            FlexFonts.byId(prefs.chatFont)
        }
    }
    val typography = remember(appFontFamily) { dcTypographyFor(appFontFamily) }

    val view = LocalView.current
    val markdownTypeface by produceState<Typeface?>(
        if (view.isInEditMode) null else peekNativeFontTypeface(prefs.chatFont),
        appCtx,
        prefs.chatFont,
        fontCacheVer,
        view.isInEditMode,
    ) {
        if (view.isInEditMode) {
            value = null
            return@produceState
        }
        value = if (isNativeFontTypefaceCached(prefs.chatFont)) {
            peekNativeFontTypeface(prefs.chatFont)
        } else {
            withContext(Dispatchers.IO) {
                resolveNativeFontTypeface(appCtx, prefs.chatFont)
            }
        }
    }
    val markdownMonoTypeface by produceState<Typeface?>(
        initialValue = if (view.isInEditMode) null else peekNativeFontTypeface("mono"),
        key1 = appCtx,
        key2 = fontCacheVer,
        key3 = view.isInEditMode,
    ) {
        if (view.isInEditMode) {
            value = null
            return@produceState
        }
        value = if (isNativeFontTypefaceCached("mono")) {
            peekNativeFontTypeface("mono")
        } else {
            withContext(Dispatchers.IO) {
                resolveNativeFontTypeface(appCtx, "mono")
            }
        }
    }

    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findHostActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(
        LocalEditorialFontFamily provides editorialFontFamily,
        LocalCodeFontFamily provides FlexFonts.JetBrainsMono,
        LocalMarkdownTypeface provides markdownTypeface,
        LocalMarkdownMonoTypeface provides markdownMonoTypeface,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = typography,
            shapes = DcShapes,
            content = content,
        )
    }
}
