package cn.adgry.maling.theme.presets

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import cn.adgry.maling.theme.PresetTheme

/** MChat 主题移植（色值取自 M-Foundry/MChat，高对比不透明 tonal 表面与容器，暗黑/AMOLED 全可读） */

private fun mchatTheme(
    id: String,
    name: String,
    lightPrimary: Color,
    lightOnPrimary: Color,
    darkPrimary: Color,
    darkOnPrimary: Color,
    sameDayNight: Boolean = false,
): PresetTheme {
    val dp = if (sameDayNight) lightPrimary else darkPrimary
    val dOnP = if (sameDayNight) lightOnPrimary else darkOnPrimary

    // Light tonal tokens (opaque, high-contrast)
    val lightNeutral = Color(0xFFFFFFFF)
    val lightPrimaryContainer = if (lightPrimary.luminance() < 0.05f) {
        Color(0xFFE5E7EB)
    } else {
        lerp(lightNeutral, lightPrimary, 0.16f)
    }
    val lightOnPrimaryContainer = if (lightPrimary.luminance() < 0.05f) {
        Color(0xFF141518)
    } else {
        lerp(lightPrimary, Color(0xFF0E0E10), 0.58f)
    }
    val lightSecondary = lerp(lightPrimary, Color(0xFF525660), 0.45f)
    val lightSecondaryContainer = lerp(Color(0xFFF3F4F6), lightPrimary, 0.10f)
    val lightOnSecondaryContainer = Color(0xFF1D1E22)
    val lightTertiary = lerp(lightPrimary, Color(0xFF3E6373), 0.55f)
    val lightTertiaryContainer = lerp(Color(0xFFF1F5F8), lightPrimary, 0.10f)
    val lightOnTertiaryContainer = Color(0xFF19242B)

    // Dark tonal tokens (opaque deep container + crisp bright foreground — contrast > 8:1)
    val darkBase = Color(0xFF141518)
    val darkPrimaryContainer = if (dp.luminance() > 0.85f) {
        Color(0xFF2F3136)
    } else {
        lerp(Color(0xFF191B20), dp, 0.30f)
    }
    val darkOnPrimaryContainer = if (dp.luminance() > 0.85f) {
        Color(0xFFF5F6F8)
    } else {
        lerp(dp, Color(0xFFFFFFFF), 0.74f)
    }
    val darkSecondary = if (dp.luminance() > 0.85f) {
        Color(0xFFD0D2D8)
    } else {
        lerp(dp, Color(0xFFB8BDC8), 0.40f)
    }
    val darkOnSecondary = Color(0xFF16181C)
    val darkSecondaryContainer = Color(0xFF272930)
    val darkOnSecondaryContainer = Color(0xFFEAECEF)
    val darkTertiary = lerp(dp, Color(0xFFA7C7D8), 0.50f)
    val darkOnTertiary = Color(0xFF132028)
    val darkTertiaryContainer = Color(0xFF243038)
    val darkOnTertiaryContainer = Color(0xFFDCEBF3)

    return PresetTheme(
        id = id,
        name = name,
        light = lightColorScheme(
            primary = lightPrimary,
            onPrimary = lightOnPrimary,
            primaryContainer = lightPrimaryContainer,
            onPrimaryContainer = lightOnPrimaryContainer,
            secondary = lightSecondary,
            onSecondary = Color.White,
            secondaryContainer = lightSecondaryContainer,
            onSecondaryContainer = lightOnSecondaryContainer,
            tertiary = lightTertiary,
            onTertiary = Color.White,
            tertiaryContainer = lightTertiaryContainer,
            onTertiaryContainer = lightOnTertiaryContainer,
            error = Color(0xFFBA1A1A),
            onError = Color.White,
            errorContainer = Color(0xFFFFDAD6),
            onErrorContainer = Color(0xFF93000A),
            background = Color(0xFFFAFAFC),
            onBackground = Color(0xFF18191C),
            surface = Color(0xFFFAFAFC),
            onSurface = Color(0xFF18191C),
            surfaceVariant = Color(0xFFECEEF2),
            onSurfaceVariant = Color(0xFF494C54),
            outline = Color(0xFF7B7F89),
            outlineVariant = Color(0xFFD4D7DF),
            inverseSurface = Color(0xFF2B2D33),
            inverseOnSurface = Color(0xFFF3F4F6),
            inversePrimary = dp,
            surfaceDim = Color(0xFFE6E8EC),
            surfaceBright = Color(0xFFFFFFFF),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF6F7F9),
            surfaceContainer = Color(0xFFF1F2F6),
            surfaceContainerHigh = Color(0xFFEAECEF),
            surfaceContainerHighest = Color(0xFFE2E5EA),
        ),
        dark = darkColorScheme(
            primary = dp,
            onPrimary = dOnP,
            primaryContainer = darkPrimaryContainer,
            onPrimaryContainer = darkOnPrimaryContainer,
            secondary = darkSecondary,
            onSecondary = darkOnSecondary,
            secondaryContainer = darkSecondaryContainer,
            onSecondaryContainer = darkOnSecondaryContainer,
            tertiary = darkTertiary,
            onTertiary = darkOnTertiary,
            tertiaryContainer = darkTertiaryContainer,
            onTertiaryContainer = darkOnTertiaryContainer,
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005),
            errorContainer = Color(0xFF93000A),
            onErrorContainer = Color(0xFFFFDAD6),
            background = darkBase,
            onBackground = Color(0xFFECEEF2),
            surface = darkBase,
            onSurface = Color(0xFFECEEF2),
            surfaceVariant = Color(0xFF2B2E35),
            onSurfaceVariant = Color(0xFFC4C7D0),
            outline = Color(0xFF8C909C),
            outlineVariant = Color(0xFF3A3E48),
            inverseSurface = Color(0xFFECEEF2),
            inverseOnSurface = Color(0xFF24262B),
            inversePrimary = lightPrimary,
            surfaceDim = Color(0xFF101114),
            surfaceBright = Color(0xFF343740),
            surfaceContainerLowest = Color(0xFF0E0F12),
            surfaceContainerLow = Color(0xFF1A1B20),
            surfaceContainer = Color(0xFF202228),
            surfaceContainerHigh = Color(0xFF2A2D35),
            surfaceContainerHighest = Color(0xFF343842),
        ),
    )
}

val MiyouOrangeTheme = mchatTheme("miyou", "米柚橙", Color(0xFFFF7E00), Color(0xFFFFFFFF), Color(0xFFFF9B3D), Color(0xFF3B1A00))
val PureWhiteTheme = mchatTheme("purewhite", "纯白", Color(0xFF111113), Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0xFF111113))
val ClassicGreenTheme = mchatTheme("green", "经典绿", Color(0xFF006E2A), Color(0xFFFFFFFF), Color(0xFF5CDB78), Color(0xFF003913))
val ClassicPurpleTheme = mchatTheme("purple", "经典紫", Color(0xFF6650A4), Color(0xFFFFFFFF), Color(0xFFD0BCFF), Color(0xFF381E72))
val MikuGreenTheme = mchatTheme("miku", "初音绿", Color(0xFF199B93), Color(0xFFFFFFFF), Color(0xFF4CD6CC), Color(0xFF003734))
val TetoRedTheme = mchatTheme("teto", "重音红", Color(0xFFD93A49), Color(0xFFFFFFFF), Color(0xFFFF8A93), Color(0xFF5C0A15))
val DeepBlueTheme = mchatTheme("deepblue", "深空蓝", Color(0xFF0B57D0), Color(0xFFFFFFFF), Color(0xFFA8C7FA), Color(0xFF062E6F))
val SilenceGreenTheme = mchatTheme("silence", "静默绿", Color(0xFF3D7D87), Color(0xFFFFFFFF), Color(0xFF8FCED0), Color(0xFF00363A))
