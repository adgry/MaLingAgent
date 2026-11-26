package cn.adgry.maling.tools

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.PluginManifest
import cn.adgry.maling.data.PluginTool
import cn.adgry.maling.plugin.PluginExecutor
import cn.adgry.maling.service.MlAccessibilityService
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.shell.SshClient
import android.content.Context
import android.os.Build
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** 内置工具集 + 插件工具装配 */
object BuiltinTools {

    private lateinit var appContext: Context
    fun init(ctx: Context) { appContext = ctx.applicationContext }
    fun appContext(): Context = appContext

    /** 应用内页面导航回调（ChatScreen 注册：AI 可打开终端/设置等页面） */
    @Volatile
    var navigateCallback: ((String) -> Unit)? = null

    private fun obj(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): kotlinx.serialization.json.JsonObject = buildJsonObject(block)

    // ============ 文件读写工具 ============
    val fsRead = ToolDef(
        name = "fs_read",
        description = "读取手机本地文本文件。相对路径（如 \"notes.txt\" 或 \"src/Main.kt\"）= 工作区文件（用户导入的文件都在工作区）；绝对路径 = 应用沙箱内可读路径（工作区外受 Android 系统权限限制）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string"); put("description", "文件路径（推荐工作区相对路径，或可读的绝对路径）") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("path")) })
        },
    ) { args ->
        val path = cn.adgry.maling.util.JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path 参数"
        val resolved = resolvePath(path)
        ShellAccess.readFile(resolved).take(20000)
    }

    val fsWrite = ToolDef(
        name = "fs_write",
        description = "写入文本文件（覆盖）。相对路径 = 写入工作区；绝对路径 = 工作区外路径（需用户确认，且受 Android 应用沙箱权限限制）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string"); put("description", "目标文件路径（推荐工作区相对路径，或可写绝对路径）") })
                put("content", obj { put("type", "string"); put("description", "写入的文本内容") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("path")); add(kotlinx.serialization.json.JsonPrimitive("content"))
            })
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val path = cn.adgry.maling.util.JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val content = cn.adgry.maling.util.JsonArg.string(args, "content") ?: ""
        val resolved = resolvePath(path)
        // v0.4.7 修"文件消失/无法识别"双根因：
        // 1) 旧判断 startsWith(filesDir) 在自定义工作区（如 Download）时失效 → 相对路径误走
        //    ShellAccess 审批；relativeTo(私有workspace) 跨根抛异常。改用 workspaceRoot() 判定
        // 2) 公共目录写入后 MediaStore 不索引 → 系统文件管理器看不到/无类型图标——写入后触发扫描
        val wsRoot = workspaceRoot()
        if (resolved.startsWith(wsRoot.canonicalPath)) {
            runCatching {
                java.io.File(resolved).parentFile?.mkdirs()
                java.io.File(resolved).writeText(content)
                val sdcard = android.os.Environment.getExternalStorageDirectory().canonicalPath
                if (resolved.startsWith(sdcard)) {
                    android.media.MediaScannerConnection.scanFile(appContext, arrayOf(resolved), null, null)
                }
            }.fold(onSuccess = {
                val rel = runCatching { java.io.File(resolved).relativeTo(wsRoot).path }.getOrDefault(resolved)
                "OK（工作区: $rel）"
            }, onFailure = { "ERROR: ${it.message}" })
        } else ShellAccess.writeFile(resolved, content)
    }

    val fsList = ToolDef(
        name = "fs_list",
        description = "列出目录内容。留空或传相对路径 = 工作区目录；绝对路径 = 沙箱内可读目录（工作区外受 Android 应用沙箱限制）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string"); put("description", "目录路径（留空或传相对路径表示工作区）") })
            })
        },
    ) { args ->
        val path = cn.adgry.maling.util.JsonArg.string(args, "path") ?: ""
        ShellAccess.listDir(resolvePath(path)).take(8000)
    }

    val fsDelete = ToolDef(
        name = "fs_delete",
        description = "删除文件或目录（递归）。仅限工作区与应用可写目录（工作区外受系统沙箱限制），危险操作每次需确认",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string"); put("description", "要删除的文件或目录路径（推荐工作区相对路径）") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("path")) })
        },
        risk = ToolDef.Risk.HIGH,
    ) { args ->
        val path = cn.adgry.maling.util.JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        ShellAccess.delete(resolvePath(path))
    }

    // ============ Shell ============
    val appOpen = ToolDef(
        name = "app_open",
        description = "打开应用内页面。当用户要求打开终端/设置/统计/插件时用这个（不要用 shell 启动 Termux 等外部应用）。page 可选: terminal(应用内终端), settings(设置), stats(使用统计), plugins(插件), providers(提供商)",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("page", obj { put("type", "string"); put("enum", kotlinx.serialization.json.buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("terminal"))
                    add(kotlinx.serialization.json.JsonPrimitive("settings"))
                    add(kotlinx.serialization.json.JsonPrimitive("stats"))
                    add(kotlinx.serialization.json.JsonPrimitive("plugins"))
                    add(kotlinx.serialization.json.JsonPrimitive("providers"))
                }) })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("page")) })
        },
        risk = ToolDef.Risk.LOW,
    ) { args ->
        val page = cn.adgry.maling.util.JsonArg.string(args, "page") ?: return@ToolDef "ERROR: 缺少 page"
        val valid = listOf("terminal", "settings", "stats", "plugins", "providers")
        if (page !in valid) return@ToolDef "ERROR: page 须为 ${valid.joinToString("/")}"
        navigateCallback?.invoke(page) ?: return@ToolDef "ERROR: 界面未就绪"
        "OK: 已打开 $page"
    }

    val sshExec = ToolDef(
        name = "ssh_exec",
        description = "通过 SSH 在远程主机执行命令（需在「设置 → 工具与权限 → SSH 远程主机」配置）。适合服务端运维、远程文件处理与脚本运行",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("command", obj { put("type", "string"); put("description", "远程 shell 命令") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("command")) })
        },
        risk = ToolDef.Risk.HIGH,
    ) { args ->
        val cmd = cn.adgry.maling.util.JsonArg.string(args, "command") ?: return@ToolDef "ERROR: 缺少 command"
        SshClient.exec(cmd)
    }

    val sshForward = ToolDef(
        name = "ssh_forward",
        description = "建立 SSH 本地端口转发隧道（把远程内网服务映射到 127.0.0.1）。local_port=本地端口, remote_host/remote_port=远端目标（如内网 LLM API）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("local_port", obj { put("type", "integer") })
                put("remote_host", obj { put("type", "string") })
                put("remote_port", obj { put("type", "integer") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("local_port")); add(kotlinx.serialization.json.JsonPrimitive("remote_host")); add(kotlinx.serialization.json.JsonPrimitive("remote_port")) })
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val lp = cn.adgry.maling.util.JsonArg.int(args, "local_port") ?: return@ToolDef "ERROR: 缺少 local_port"
        val rh = cn.adgry.maling.util.JsonArg.string(args, "remote_host") ?: return@ToolDef "ERROR: 缺少 remote_host"
        val rp = cn.adgry.maling.util.JsonArg.int(args, "remote_port") ?: return@ToolDef "ERROR: 缺少 remote_port"
        SshClient.forward(lp, rh, rp)
    }

    val linuxExec = ToolDef(
        name = "linux_exec", risk = ToolDef.Risk.HIGH,
        description = "在内置 Linux 沙箱执行命令（优先 PRoot Ubuntu，不可用时自动降级内嵌 Termux / 本地应用沙箱）。工作目录自动映射为 /home/user/workspace（即工作区）。Python 脚本推荐用 python_run，Node.js 用 node_run",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("command", obj { put("type", "string"); put("description", "要执行的 shell 命令") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("command")) })
        },
    ) { args ->
        val cmd = cn.adgry.maling.util.JsonArg.string(args, "command") ?: return@ToolDef "ERROR: 缺少 command"
        ShellAccess.linuxExec(cmd).take(30000)
    }

    val shellExec = ToolDef(
        name = "shell_exec",
        description = "在免提权沙盒链执行 shell 命令（按 AXS 桥接[若已配] → PRoot Ubuntu → 内嵌 Termux → 本地沙箱 自动降级）。危险操作，每次需用户确认（可在会话内记住）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("command", obj { put("type", "string"); put("description", "要执行的命令") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("command")) })
        },
        risk = ToolDef.Risk.HIGH,
    ) { args ->
        val cmd = cn.adgry.maling.util.JsonArg.string(args, "command") ?: return@ToolDef "ERROR: 缺少 command"
        ShellAccess.exec(cmd).take(20000)
    }

    // ============ HTTP ============
    val httpRequest = ToolDef(
        name = "http_request",
        risk = ToolDef.Risk.MEDIUM,
        description = "发起 HTTP 请求（GET/POST/PUT/DELETE），可请求任意 URL，用于查资料、调用 web API",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("method", obj { put("type", "string"); put("enum", kotlinx.serialization.json.buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("GET")); add(kotlinx.serialization.json.JsonPrimitive("POST")); add(kotlinx.serialization.json.JsonPrimitive("PUT")); add(kotlinx.serialization.json.JsonPrimitive("DELETE"))
                }) })
                put("url", obj { put("type", "string") })
                put("headers", obj { put("type", "object"); put("description", "可选请求头") })
                put("body", obj { put("type", "string"); put("description", "可选请求体") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("url")) })
        },
    ) { args ->
        cn.adgry.maling.plugin.PluginExecutor.executeRaw(args)
    }

    // ============ 记忆 ============
    val memorySave = ToolDef(
        name = "memory_save",
        description = "把重要信息保存到长期记忆（跨会话保留），键值对形式",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("key", obj { put("type", "string") })
                put("value", obj { put("type", "string") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("key")); add(kotlinx.serialization.json.JsonPrimitive("value")) })
        },
    ) { args ->
        val key = cn.adgry.maling.util.JsonArg.string(args, "key") ?: "general"
        val value = cn.adgry.maling.util.JsonArg.string(args, "value") ?: ""
        val dir = File(appContext.filesDir, "memory").apply { mkdirs() }
        File(dir, "$key.md").writeText(value)
        "已保存到记忆: $key"
    }

    val memoryRead = ToolDef(
        name = "memory_read",
        description = "读取长期记忆（列出全部或读指定键）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("key", obj { put("type", "string"); put("description", "要读的键，留空则列出全部键") })
            })
        },
    ) { args ->
        val dir = File(appContext.filesDir, "memory")
        val key = cn.adgry.maling.util.JsonArg.string(args, "key")
        if (key.isNullOrBlank()) {
            dir.listFiles()?.joinToString("\n") { it.nameWithoutExtension } ?: "(记忆为空)"
        } else {
            File(dir, "$key.md").takeIf { it.exists() }?.readText()?.take(8000) ?: "(无此记忆: $key)"
        }
    }

    // ============ 设备 ============
    val appList = ToolDef(
        name = "app_list",
        description = "列出手机上已安装的应用（包名+名称）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("keyword", obj { put("type", "string"); put("description", "可选过滤关键字") })
            })
        },
    ) { args ->
        val kw = cn.adgry.maling.util.JsonArg.string(args, "keyword")?.lowercase()
        val pm = appContext.packageManager
        pm.getInstalledPackages(0)
            .mapNotNull { pi -> (pi.applicationInfo?.loadLabel(pm)?.toString() ?: "") to pi.packageName }
            .filter { kw.isNullOrBlank() || it.second.contains(kw, true) || it.first.lowercase().contains(kw) }
            .take(300)
            .joinToString("\n") { "${it.second} (${it.first})" }
    }

    val deviceInfo = ToolDef(
        name = "device_info",
        description = "获取设备与运行环境信息（型号/系统/当前 Shell 沙箱通道/无障碍服务状态/ABI）",
        parameters = obj { put("type", "object"); put("properties", obj {}) },
    ) { _ ->
        buildString {
            appendLine("型号: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Shell通道: ${ShellAccess.availableMode()}")
            appendLine("无障碍: ${if (MlAccessibilityService.isEnabled()) "已启用（支持读屏/手势/截屏）" else "未启用"}")
            appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
        }
    }

    // ============ UI 自动化（无障碍） ============
    val uiSnapshot = ToolDef(
        name = "ui_snapshot",
        description = "读取当前屏幕的文本节点快照（需要开启无障碍服务），返回界面元素及其坐标",
        parameters = obj { put("type", "object"); put("properties", obj {}) },
    ) { _ -> MlAccessibilityService.snapshot() }

    val uiTap = ToolDef(
        name = "ui_tap",
        description = "点击屏幕指定坐标（需要开启无障碍服务）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("x", obj { put("type", "integer") })
                put("y", obj { put("type", "integer") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("x")); add(kotlinx.serialization.json.JsonPrimitive("y")) })
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val x = cn.adgry.maling.util.JsonArg.int(args, "x") ?: return@ToolDef "ERROR: 缺少 x"
        val y = cn.adgry.maling.util.JsonArg.int(args, "y") ?: return@ToolDef "ERROR: 缺少 y"
        if (MlAccessibilityService.tap(x.toFloat(), y.toFloat())) "已点击 ($x,$y)"
        else "ERROR: 无障碍服务未启用，请在「设置 → 工具与权限 → 无障碍服务」开启后重试"
    }

    val uiBack = ToolDef(
        name = "ui_back", description = "按系统返回键（需要开启无障碍服务）",
        parameters = obj { put("type", "object"); put("properties", obj {}) },
    ) { _ -> if (MlAccessibilityService.back()) "OK" else "ERROR: 无障碍服务未启用，请在「设置 → 工具与权限」开启" }

    val uiHome = ToolDef(
        name = "ui_home", description = "回到系统桌面（需要开启无障碍服务）",
        parameters = obj { put("type", "object"); put("properties", obj {}) },
    ) { _ -> if (MlAccessibilityService.home()) "OK" else "ERROR: 无障碍服务未启用，请在「设置 → 工具与权限」开启" }

    val uiScroll = ToolDef(
        name = "ui_scroll", description = "滑动当前屏幕（需要开启无障碍服务）",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("down", obj { put("type", "boolean"); put("description", "true=下滑 false=上滑") }) })
        },
    ) { args ->
        val down = cn.adgry.maling.util.JsonArg.bool(args, "down") ?: true
        if (MlAccessibilityService.scroll(down)) "OK" else "ERROR: 无障碍服务未启用，请在「设置 → 工具与权限」开启"
    }

    val notify = ToolDef(
        name = "notify",
        description = "发送系统通知（用于任务完成提醒等）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("title", obj { put("type", "string") })
                put("text", obj { put("type", "string") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("title")) })
        },
    ) { args ->
        val title = cn.adgry.maling.util.JsonArg.string(args, "title") ?: cn.adgry.maling.util.AppConfig.APP_NAME
        val text = cn.adgry.maling.util.JsonArg.string(args, "text") ?: ""
        cn.adgry.maling.util.Notify.post(appContext, title, text)
        "已发送通知"
    }

    /** 相对路径 → 工作区绝对路径（尊重自定义工作区）；绝对路径原样返回 */
    private fun resolvePath(path: String): String {
        if (path.startsWith("/")) return path
        val ws = workspaceRoot()
        return java.io.File(ws, path.removePrefix("./")).canonicalPath
    }

    /** 当前工作区根（自定义目录或应用私有） */
    fun workspaceRoot(): java.io.File {
        val custom = cn.adgry.maling.data.WorkspaceConfig.dir
        val ws = if (custom.isNotBlank()) java.io.File(custom) else java.io.File(appContext.filesDir, "workspace")
        ws.mkdirs()
        return ws
    }

    // ============ 技能读取 ============
    val skillRead = ToolDef(
        name = "skill_read",
        description = "读取已安装技能（Skill）的完整说明文档。先用 skill_list 看有哪些技能，需要某技能的详细用法时调用此工具",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("name", obj { put("type", "string"); put("description", "技能名") }) })
            put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("name")) })
        },
    ) { args ->
        val name = cn.adgry.maling.util.JsonArg.string(args, "name") ?: return@ToolDef "ERROR: 缺少 name"
        val repo = cn.adgry.maling.data.SkillRepo(appContext)
        val sk = repo.list().find { it.name.equals(name, true) && it.enabled }
            ?: return@ToolDef "ERROR: 未安装或未启用的技能: $name（用 skill_list 查看）"
        "技能 ${sk.name}：\n${sk.content.take(20000)}"
    }

    val skillList = ToolDef(
        name = "skill_list",
        description = "列出已安装的技能（名称+简介）",
        parameters = obj { put("type", "object"); put("properties", obj {}) },
    ) { _ ->
        val repo = cn.adgry.maling.data.SkillRepo(appContext)
        val all = repo.list().filter { it.enabled }
        if (all.isEmpty()) "(无已安装技能)" else all.joinToString("\n") { "${it.name}: ${it.description.take(100)}" }
    }

    val all: List<ToolDef> = listOf(
        fsRead, fsWrite, fsList, fsDelete, shellExec, httpRequest, appOpen, linuxExec, sshExec, sshForward,
        memorySave, memoryRead, appList, deviceInfo,
        uiSnapshot, uiTap, uiBack, uiHome, uiScroll, notify,
        skillRead, skillList,
    )

    /** 装配插件工具 */
    fun pluginTools(manifests: List<PluginManifest>): List<ToolDef> =
        manifests.filter { it.enabled }.flatMap { m ->
            m.tools.map { t: PluginTool -> PluginExecutor.toToolDef(t) }
        }
}
