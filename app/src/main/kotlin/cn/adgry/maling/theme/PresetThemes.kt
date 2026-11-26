package cn.adgry.maling.theme

import androidx.compose.material3.ColorScheme
import cn.adgry.maling.theme.presets.AutumnThemePreset
import cn.adgry.maling.theme.presets.OperitPaperTheme
import cn.adgry.maling.theme.presets.BlackThemePreset
import cn.adgry.maling.theme.presets.ClaudeThemePreset
import cn.adgry.maling.theme.presets.MinimalThemePreset
import cn.adgry.maling.theme.presets.OceanThemePreset
import cn.adgry.maling.theme.presets.SakuraThemePreset
import cn.adgry.maling.theme.presets.SpringThemePreset
import cn.adgry.maling.theme.presets.MiyouOrangeTheme
import cn.adgry.maling.theme.presets.PureWhiteTheme
import cn.adgry.maling.theme.presets.ClassicGreenTheme
import cn.adgry.maling.theme.presets.ClassicPurpleTheme
import cn.adgry.maling.theme.presets.MikuGreenTheme
import cn.adgry.maling.theme.presets.TetoRedTheme
import cn.adgry.maling.theme.presets.DeepBlueTheme
import cn.adgry.maling.theme.presets.SilenceGreenTheme

/** 主题预设（色值移植自 rikkahub，遵循其 Apache-2.0 许可） */
data class PresetTheme(
    val id: String,
    val name: String,
    val light: ColorScheme,
    val dark: ColorScheme,
) {
    fun scheme(useDark: Boolean): ColorScheme = if (useDark) dark else light
}

val PresetThemes = listOf(
    OperitPaperTheme,
    SakuraThemePreset,
    OceanThemePreset,
    SpringThemePreset,
    AutumnThemePreset,
    BlackThemePreset,
    MinimalThemePreset,
    ClaudeThemePreset,
    // MChat 移植主题
    MiyouOrangeTheme,
    PureWhiteTheme,
    ClassicGreenTheme,
    ClassicPurpleTheme,
    MikuGreenTheme,
    TetoRedTheme,
    DeepBlueTheme,
    SilenceGreenTheme,
)

fun findPresetTheme(id: String): PresetTheme =
    PresetThemes.find { it.id == id } ?: ClaudeThemePreset
