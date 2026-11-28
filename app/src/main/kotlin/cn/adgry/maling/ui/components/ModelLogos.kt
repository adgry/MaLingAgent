package cn.adgry.maling.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cn.adgry.maling.R

/** AI 品牌 Logo（@lobehub/icons MIT 光栅化位图 — 自动适配深色/AMOLED 对比度） */
object ModelLogos {

    /** Verified pure-black monochrome drawables that vanish on dark/AMOLED surfaces unless tinted. */
    private val MONOCHROME_DARK_RES = setOf(
        R.drawable.nm_agnes,
        R.drawable.nm_anthropic,
        R.drawable.nm_grok,
        R.drawable.nm_groq,
        R.drawable.nm_lmstudio,
        R.drawable.nm_midjourney,
        R.drawable.nm_ollama,
        R.drawable.nm_openai,
        R.drawable.nm_suno,
        R.drawable.nm_xai,
        R.drawable.nm_xiaomimimo,
    )

    /** Deep-colored brand logos whose dark pigments lose contrast on pure black unless backed lightly. */
    private val DEEP_COLOR_RES = setOf(
        R.drawable.nm_siliconcloud,
        R.drawable.nm_qwen,
        R.drawable.nm_fireworks,
        R.drawable.nm_baidu,
    )

    private fun wordRx(vararg words: String): Regex =
        Regex("(?i)(?:^|[^a-z])(?:" + words.joinToString("|") { Regex.escape(it) } + ")(?:[^a-z]|$)")

    // Precompiled top-level regexes — zero Regex compilation during Compose recomposition (#70 P2 #21).
    private val RX_MIMO = wordRx("xiaomimimo", "mimo")
    private val RX_OPENAI = wordRx("gpt", "openai")
    private val RX_OPENAI_O = Regex("(?i)\\bo[1345]\\b")
    private val RX_CLAUDE = wordRx("claude")
    private val RX_ANTHROPIC = wordRx("anthropic")
    private val RX_DEEPSEEK = wordRx("deepseek")
    private val RX_GEMINI = wordRx("gemini")
    private val RX_ZHIPU = wordRx("glm", "zhipu", "chatglm")
    private val RX_QWEN = wordRx("qwen", "qwq", "alibaba", "qvq", "dashscope")
    private val RX_SILICON = wordRx("siliconcloud", "siliconflow")
    private val RX_LMSTUDIO = wordRx("lmstudio")
    private val RX_KIMI = wordRx("kimi", "moonshot")
    private val RX_DOUBAO = wordRx("doubao", "bytedance")
    private val RX_STEP = wordRx("step")
    private val RX_MINIMAX = wordRx("minimax", "abab")
    private val RX_GROK = wordRx("grok")
    private val RX_XAI = wordRx("xai")
    private val RX_NVIDIA = wordRx("nvidia", "nemotron")
    private val RX_OLLAMA = wordRx("ollama", "llama")
    private val RX_OPENROUTER = wordRx("openrouter")
    private val RX_HF = wordRx("huggingface", "hf")
    private val RX_MISTRAL = wordRx("mistral", "mixtral")
    private val RX_BAICHUAN = wordRx("baichuan")
    private val RX_AGNES = wordRx("agnes")
    private val RX_PERPLEXITY = wordRx("perplexity")
    private val RX_COHERE = wordRx("cohere", "command")
    private val RX_YI = wordRx("yi", "01ai")
    private val RX_HUNYUAN = wordRx("hunyuan", "tencent")
    private val RX_SPARK = wordRx("spark")
    private val RX_BAIDU = wordRx("wenxin", "ernie", "baidu")
    private val RX_COPILOT = wordRx("copilot")
    private val RX_GROQ = wordRx("groq")
    private val RX_TOGETHER = wordRx("together")
    private val RX_FIREWORKS = wordRx("fireworks")
    private val RX_MIDJOURNEY = wordRx("midjourney", "mj")
    private val RX_SUNO = wordRx("suno")
    private val RX_KLING = wordRx("kling")
    private val RX_LUMA = wordRx("luma")
    private val RX_MICROSOFT = wordRx("microsoft", "phi", "wizardlm")
    private val RX_CODEX = wordRx("codex")

    fun resFor(model: String): Int = when {
        RX_MIMO.containsMatchIn(model) || model.contains("小米") -> R.drawable.nm_xiaomimimo
        RX_OPENAI.containsMatchIn(model) || RX_OPENAI_O.containsMatchIn(model) -> R.drawable.nm_openai
        RX_CLAUDE.containsMatchIn(model) -> R.drawable.nm_claude
        RX_ANTHROPIC.containsMatchIn(model) -> R.drawable.nm_anthropic
        RX_DEEPSEEK.containsMatchIn(model) || model.contains("深度求索") || model.contains("深度") -> R.drawable.nm_deepseek
        RX_GEMINI.containsMatchIn(model) || model.contains("google", ignoreCase = true) -> R.drawable.nm_gemini
        RX_ZHIPU.containsMatchIn(model) || model.contains("智谱") -> R.drawable.nm_zhipu
        RX_QWEN.containsMatchIn(model) || model.contains("dash scope", ignoreCase = true) || model.contains("通义") || model.contains("千问") -> R.drawable.nm_qwen
        RX_SILICON.containsMatchIn(model) || model.contains("silicon cloud", ignoreCase = true) || model.contains("硅基") -> R.drawable.nm_siliconcloud
        RX_LMSTUDIO.containsMatchIn(model) || model.contains("lm studio", ignoreCase = true) -> R.drawable.nm_lmstudio
        RX_KIMI.containsMatchIn(model) || model.contains("月之暗面") -> R.drawable.nm_kimi
        RX_DOUBAO.containsMatchIn(model) || model.contains("豆包") -> R.drawable.nm_doubao
        RX_STEP.containsMatchIn(model) || model.contains("阶跃") -> R.drawable.nm_stepfun
        RX_MINIMAX.containsMatchIn(model) -> R.drawable.nm_minimax
        RX_GROK.containsMatchIn(model) -> R.drawable.nm_grok
        RX_XAI.containsMatchIn(model) -> R.drawable.nm_xai
        RX_NVIDIA.containsMatchIn(model) -> R.drawable.nm_nvidia
        RX_OLLAMA.containsMatchIn(model) -> R.drawable.nm_ollama
        RX_OPENROUTER.containsMatchIn(model) -> R.drawable.nm_openrouter
        RX_HF.containsMatchIn(model) -> R.drawable.nm_huggingface
        RX_MISTRAL.containsMatchIn(model) -> R.drawable.nm_mistral
        RX_BAICHUAN.containsMatchIn(model) || model.contains("百川") -> R.drawable.nm_baichuan
        RX_AGNES.containsMatchIn(model) -> R.drawable.nm_agnes
        RX_PERPLEXITY.containsMatchIn(model) -> R.drawable.nm_perplexity
        RX_COHERE.containsMatchIn(model) -> R.drawable.nm_cohere
        RX_YI.containsMatchIn(model) || model.contains("零一") -> R.drawable.nm_yi
        RX_HUNYUAN.containsMatchIn(model) || model.contains("混元") || model.contains("腾讯") -> R.drawable.nm_hunyuan
        RX_SPARK.containsMatchIn(model) || model.contains("星火") -> R.drawable.nm_spark
        RX_BAIDU.containsMatchIn(model) || model.contains("文心") || model.contains("千帆") || model.contains("百度") -> R.drawable.nm_baidu
        RX_COPILOT.containsMatchIn(model) -> R.drawable.nm_copilot
        RX_GROQ.containsMatchIn(model) -> R.drawable.nm_groq
        RX_TOGETHER.containsMatchIn(model) -> R.drawable.nm_together
        RX_FIREWORKS.containsMatchIn(model) -> R.drawable.nm_fireworks
        RX_MIDJOURNEY.containsMatchIn(model) -> R.drawable.nm_midjourney
        RX_SUNO.containsMatchIn(model) -> R.drawable.nm_suno
        RX_KLING.containsMatchIn(model) || model.contains("可灵") -> R.drawable.nm_kling
        RX_LUMA.containsMatchIn(model) -> R.drawable.nm_luma
        RX_MICROSOFT.containsMatchIn(model) -> R.drawable.nm_microsoft
        RX_CODEX.containsMatchIn(model) -> R.drawable.nm_codex
        else -> R.drawable.nm_openai
    }

    fun colorFilterFor(resId: Int, isDark: Boolean, onSurface: Color): ColorFilter? =
        if (isDark && resId in MONOCHROME_DARK_RES) ColorFilter.tint(onSurface) else null

    fun badgeColorFor(resId: Int, isDark: Boolean, defaultContainer: Color): Color =
        if (isDark && resId in DEEP_COLOR_RES) Color(0xFFE8EBF0) else defaultContainer
}

@Composable
fun ModelLogo(model: String, size: Dp = 28.dp) {
    val resId = remember(model) { ModelLogos.resFor(model) }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val badgeBg = ModelLogos.badgeColorFor(resId, isDark, MaterialTheme.colorScheme.surfaceContainerHigh)
    val filter = ModelLogos.colorFilterFor(resId, isDark, MaterialTheme.colorScheme.onSurface)
    Box(
        Modifier.size(size).background(badgeBg, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(resId),
            contentDescription = model,
            colorFilter = filter,
            modifier = Modifier.size(size * 0.68f),
        )
    }
}
