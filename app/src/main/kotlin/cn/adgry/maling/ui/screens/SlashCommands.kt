package cn.adgry.maling.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.SkillRepo

/**
 * 斜杠命令（opencode/openclaude 式）：
 * /new /clear /compact /context /model /stats /export /copy /think /ctx /skills /help
 */
object SlashCommands {

    data class Def(val name: String, val desc: String, val takesArg: Boolean = false)

    val definitions = listOf(
        Def("/new", "新建会话"),
        Def("/clear", "清空当前会话消息"),
        Def("/compact", "压缩上下文（保留摘要）"),
        Def("/context", "开启新上下文（保留历史）"),
        Def("/model", "打开模型选择器"),
        Def("/stats", "查看使用统计"),
        Def("/export", "导出会话为 Markdown 到工作区"),
        Def("/copy", "复制 AI 最后一条回复"),
        Def("/think", "设置推理等级：/think high", takesArg = true),
        Def("/ctx", "设置上下文档位：/ctx 1m", takesArg = true),
        Def("/macro", "打开或运行多步工作流宏"),
        Def("/prompt", "打开提示词模板库"),
        Def("/skills", "列出已安装技能"),
        Def("/help", "显示命令帮助"),
    )

    /** 校验是否已配置可用提供商与模型，防止无提供商时写入空转用户气泡 */
    fun hasAvailableProvider(settings: AppSettings, session: ChatSession?): Boolean {
        val provider = settings.providers.find { it.id == session?.providerId && it.enabled }
            ?: settings.providers.firstOrNull { it.enabled && it.enabledModels.isNotEmpty() }
            ?: settings.providers.firstOrNull { it.enabled }
        return provider != null && (!session?.modelId.isNullOrBlank() || provider.enabledModels.isNotEmpty())
    }

    /** 执行命令；返回 true=已处理（不发送 LLM） */
    fun execute(
        vm: cn.adgry.maling.AppViewModel,
        raw: String,
        openModelPicker: () -> Unit,
        openStats: () -> Unit,
        context: () -> Context,
        preloadedSkills: List<SkillRepo.Skill>? = null,
        currentSettings: AppSettings? = null,
        openMacros: (() -> Unit)? = null,
        openPrompts: (() -> Unit)? = null,
    ): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("/")) return false
        val body = trimmed.removePrefix("/").trim()
        // 单独发送 "/" 时给出提示，不创建无意义的 "/" 气泡或污染会话标题
        if (body.isEmpty()) {
            vm.toast.value = "请输入命令名称，或输入 /help 查看全部命令"
            return true
        }
        val parts = body.split(Regex("\\s+"), limit = 2)
        val cmd = parts.getOrNull(0)?.lowercase().orEmpty()
        val arg = parts.getOrNull(1)?.trim().orEmpty()
        return when (cmd) {
            "new" -> { vm.openSession(null); true }
            "clear" -> { vm.clearMessages(); true }
            "compact" -> { vm.compactNow(); true }
            "context", "newctx" -> {
                vm.insertContextBoundary()
                true
            }
            "model" -> { openModelPicker(); true }
            "stats" -> { openStats(); true }
            "export" -> {
                val cur = vm.activeSession.value
                if (cur != null) {
                    vm.exportSession()
                    vm.toast.value = "已导出会话至工作区 session-${cur.id.take(6)}.md"
                } else {
                    vm.toast.value = "当前没有可导出的会话"
                }
                true
            }
            "copy" -> {
                val last = vm.activeSession.value?.messages?.lastOrNull { it.role == "assistant" && it.content.isNotBlank() }
                if (last != null) {
                    val cm = context().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(cn.adgry.maling.util.AppConfig.APP_NAME, last.content))
                    vm.toast.value = "已复制 AI 最后一条回复"
                } else {
                    vm.toast.value = "当前会话暂无可复制的 AI 回复"
                }
                true
            }
            "think" -> {
                if (arg.isNotBlank()) {
                    val lv = if (arg.equals("off", ignoreCase = true)) "" else arg.lowercase()
                    vm.saveSettings { it.copy(reasoningEffort = lv) }
                    vm.toast.value = if (lv.isBlank()) "已关闭深度推理档位" else "已设置推理档位：$lv"
                } else {
                    vm.toast.value = "用法：/think off|low|medium|high|xhigh|max|ultra"
                }
                true
            }
            "ctx" -> {
                val v = when (arg.lowercase()) {
                    "128k", "128" -> 131072
                    "256k", "256" -> 262144
                    "512k", "512" -> 524288
                    "1m" -> 1048576
                    "2m" -> 2097152
                    "default", "默认", "" -> 0
                    else -> arg.toIntOrNull() ?: 0
                }
                vm.setSessionContext(v)
                true
            }
            "macro" -> {
                if (openMacros != null) openMacros()
                else vm.toast.value = "请在输入框输入 /macro 选择并运行工作流宏"
                true
            }
            "prompt" -> {
                if (openPrompts != null) openPrompts()
                else vm.toast.value = "请在输入框输入 /prompt 选择提示词模板"
                true
            }
            "skills" -> {
                val list = preloadedSkills ?: runCatching { SkillRepo(context()).list() }.getOrDefault(emptyList())
                vm.appendLocalNotice(
                    "已安装技能（${list.size}）：\n" +
                        if (list.isEmpty()) "（暂无已安装技能）"
                        else list.joinToString("\n") { "· /${it.name} — ${it.description}" },
                )
                true
            }
            "help" -> {
                vm.appendLocalNotice(
                    buildString {
                        append("斜杠命令：\n")
                        definitions.forEach { append("${it.name.padEnd(10)} ${it.desc}\n") }
                        append("\n技能也可用 /技能名 [任务参数] 触发（详见技能页）")
                    },
                )
                true
            }
            else -> {
                // 技能触发：/skillname <args> → 完整保留用户参数并提示 AI 先读取技能
                val skills = preloadedSkills ?: runCatching { SkillRepo(context()).list() }.getOrDefault(emptyList())
                val hit = skills.firstOrNull { it.enabled && it.name.equals(cmd, ignoreCase = true) }
                    ?: skills.firstOrNull { it.name.equals(cmd, ignoreCase = true) }
                if (hit != null) {
                    if (currentSettings != null && !hasAvailableProvider(currentSettings, vm.activeSession.value)) {
                        vm.toast.value = "未配置可用 API 提供商，请先到「提供商」页配置"
                        return true
                    }
                    val prompt = if (arg.isNotBlank()) {
                        "（调用技能 ${hit.name}：先 skill_read 了解用法再执行任务）\n$arg"
                    } else {
                        "（调用技能 ${hit.name}：先 skill_read 了解用法再执行任务）"
                    }
                    vm.send(prompt)
                    true
                } else {
                    false
                }
            }
        }
    }
}
