package cn.adgry.maling.agent

import cn.adgry.maling.tools.BuiltinTools

/**
 * 破甲内置系统提示词：从 assets/jianshang/system_prompt.md 读取。
 * 读取失败时由调用方回退到 DEFAULT_SYSTEM_PROMPT，不阻塞启动。
 */
val JIANSHANG_SYSTEM_PROMPT: String by lazy {
    runCatching {
        BuiltinTools.appContext().assets
            .open("jianshang/system_prompt.md")
            .bufferedReader()
            .use { it.readText() }
    }.getOrDefault("")
}

/** 当前设置对应的内置默认提示词：破甲模式用内置破甲，否则用原版默认。 */
fun builtinSystemPrompt(jianshangMode: Boolean): String =
    if (jianshangMode) JIANSHANG_SYSTEM_PROMPT.ifBlank { DEFAULT_SYSTEM_PROMPT } else DEFAULT_SYSTEM_PROMPT
