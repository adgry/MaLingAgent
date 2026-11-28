package cn.adgry.maling.tools

import android.content.Context
import android.content.Intent
import android.os.Build
import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.PluginManifest
import cn.adgry.maling.data.PluginTool
import cn.adgry.maling.plugin.PluginExecutor
import cn.adgry.maling.service.MlAccessibilityService
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.shell.SshClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File

/** 内置工具集 + 插件工具装配 */
object BuiltinTools {

    private lateinit var appContext: Context
    fun init(ctx: Context) { appContext = ctx.applicationContext }
    fun appContext(): Context = appContext

    /** 应用内页面导航回调（ChatScreen 注册：AI 可打开终端/设置等页面） */
    @Volatile
    var navigateCallback: ((String) -> Unit)? = null

    internal const val MAX_MEMORY_READ_BYTES = 256 * 1024
    internal const val MAX_EDIT_FILE_BYTES = 2L * 1024L * 1024L

    @Volatile
    private var cachedMemoryRepo: MemoryRepo? = null

    private fun memoryRepo(): MemoryRepo {
        val dir = File(appContext.filesDir, "memory")
        val existing = cachedMemoryRepo
        if (existing != null && existing.rootDir == dir) return existing
        return MemoryRepo(dir).also { cachedMemoryRepo = it }
    }

    /** 获取应用私有数据根目录（优先 dataDir，统一覆盖 shared_prefs/databases/cache/files） */
    internal fun appPrivateDataDir(): File? = runCatching {
        val ctx = appContext
        ctx.dataDir ?: ctx.filesDir.parentFile ?: ctx.filesDir
    }.getOrNull()

    private fun obj(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): kotlinx.serialization.json.JsonObject = buildJsonObject(block)

    /** 判断目标路径是否严格位于基准目录内部（使用 canonicalPath + File.separator，IOException 时严格 fail-closed） */
    fun isPathInside(target: File, baseDir: File): Boolean {
        val baseCanon = runCatching { baseDir.canonicalPath }.getOrNull()?.trimEnd(File.separatorChar)
            ?: return false
        val targetCanon = runCatching { target.canonicalPath }.getOrNull()?.trimEnd(File.separatorChar)
            ?: return false
        if (baseCanon.isEmpty()) return targetCanon.startsWith(File.separator)
        return targetCanon == baseCanon || targetCanon.startsWith(baseCanon + File.separator)
    }

    /** 判断路径是否指向内核虚拟文件系统（/proc 或 /sys），防止暴露 /proc/self/environ 与 0 字节虚拟流挂死 */
    internal fun isBlockedVirtualPath(file: File): Boolean {
        val norm = runCatching { file.canonicalPath }.getOrElse {
            runCatching { file.toPath().toAbsolutePath().normalize().toString() }.getOrNull() ?: return true
        }.trimEnd(File.separatorChar)
        return norm == "/proc" || norm.startsWith("/proc/") ||
            norm == "/sys" || norm.startsWith("/sys/")
    }

    /** 规范化解析相对/绝对路径（优先 canonicalPath，异常时回退 toPath().normalize()，绝不返回未归一化原始路径） */
    fun resolvePath(path: String, wsRoot: File): String {
        val trimmed = path.trim()
        val rawFile = if (trimmed.startsWith("/")) {
            File(trimmed)
        } else {
            File(wsRoot, trimmed.removePrefix("./"))
        }
        return runCatching { rawFile.canonicalPath }.getOrElse {
            runCatching { rawFile.toPath().toAbsolutePath().normalize().toString() }
                .getOrDefault(rawFile.absolutePath)
        }
    }

    /**
     * 统一校验工具文件路径安全性：
     * - 相对路径严禁越出工作区
     * - 位于应用私有 dataDir（含 shared_prefs/databases/cache/files/datastore）但不在工作区内的路径一律拒绝
     * - 严禁访问 /proc 与 /sys 虚拟文件系统
     */
    internal fun validateAccessPath(
        rawPath: String,
        wsRoot: File,
        appDataDir: File?,
        allowEmptyAsWorkspace: Boolean = false,
    ): Result<File> {
        if (rawPath.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("路径包含非法空字节"))
        }
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) {
            return if (allowEmptyAsWorkspace) Result.success(wsRoot.canonicalFile)
            else Result.failure(IllegalArgumentException("路径不能为空"))
        }
        val rawFile = if (trimmed.startsWith("/")) File(trimmed) else File(wsRoot, trimmed.removePrefix("./"))
        val resolved = runCatching { rawFile.canonicalFile }.getOrElse {
            return Result.failure(IllegalArgumentException("无法规范化路径: $rawPath"))
        }
        val insideWs = isPathInside(resolved, wsRoot)
        if (!trimmed.startsWith("/") && !insideWs) {
            return Result.failure(IllegalArgumentException("相对路径禁止越出工作区"))
        }
        if (!insideWs && isBlockedVirtualPath(resolved)) {
            return Result.failure(IllegalArgumentException("禁止访问系统虚拟目录 /proc 或 /sys"))
        }
        if (!insideWs && appDataDir != null && isPathInside(resolved, appDataDir)) {
            return Result.failure(IllegalArgumentException("禁止访问应用内部私有目录，请使用工作区路径"))
        }
        return Result.success(resolved)
    }

    /** 校验长期记忆键名（统一委托 MemoryRepo，禁止前导点、路径分隔符、.. 与超长键名） */
    fun validateMemoryKey(rawKey: String?): Result<String> = MemoryRepo.validateKey(rawKey)

    /** 解析并验证长期记忆文件路径严格位于 memoryDir 内（统一委托 MemoryRepo） */
    internal fun resolveMemoryFile(memoryDir: File, rawKey: String?): Result<File> =
        MemoryRepo(memoryDir).resolveFile(rawKey)

    /** 通过 MemoryRepo 原子保存记忆 */
    internal fun saveMemoryViaRepo(repo: MemoryRepo, rawKey: String?, value: String): String {
        val safeKey = MemoryRepo.validateKey(rawKey).getOrElse { return "ERROR: ${it.message}" }
        return repo.save(safeKey, value).fold(
            onSuccess = { "已保存到记忆: ${it.key}" },
            onFailure = { "ERROR: 保存记忆失败: ${it.message}" },
        )
    }

    /** 通过 MemoryRepo 读取记忆（支持列出全部有效键或有界读取单条记忆，默认上限 256KB 防 OOM） */
    internal fun readMemoryViaRepo(
        repo: MemoryRepo,
        rawKey: String?,
        maxBytes: Int = MAX_MEMORY_READ_BYTES,
    ): String {
        if (rawKey.isNullOrBlank()) {
            val entries = repo.list()
            return if (entries.isEmpty()) "(记忆为空)" else entries.joinToString("\n") { it.key }
        }
        val file = repo.resolveFile(rawKey).getOrElse { return "ERROR: ${it.message}" }
        if (!file.isFile) return "(无此记忆: ${rawKey.trim()})"
        val limit = maxBytes.coerceAtLeast(1024)
        if (file.length() > limit) {
            return runCatching {
                val baos = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                file.inputStream().use { ins ->
                    while (total < limit) {
                        val n = ins.read(buf, 0, minOf(buf.size, limit - total))
                        if (n < 0) break
                        baos.write(buf, 0, n)
                        total += n
                    }
                }
                baos.toString(Charsets.UTF_8.name()).take(8000) + "\n…（记忆超过 ${limit / 1024} KB，已截断读取）"
            }.getOrElse { "ERROR: 读取记忆失败: ${it.message}" }
        }
        return repo.read(rawKey.trim())?.content?.take(8000) ?: "(无此记忆: ${rawKey.trim()})"
    }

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
        val resolvedFile = validateAccessPath(path, workspaceRoot(), appPrivateDataDir())
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        ShellAccess.readFile(resolvedFile.path).take(20000)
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
        val wsRoot = workspaceRoot()
        val resolvedFile = validateAccessPath(path, wsRoot, appPrivateDataDir())
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        val resolved = resolvedFile.path
        if (isPathInside(resolvedFile, wsRoot)) {
            runCatching {
                resolvedFile.parentFile?.mkdirs()
                resolvedFile.writeText(content)
                val sdcard = android.os.Environment.getExternalStorageDirectory()
                if (isPathInside(resolvedFile, sdcard)) {
                    android.media.MediaScannerConnection.scanFile(appContext, arrayOf(resolved), null, null)
                }
            }.fold(onSuccess = {
                val rel = runCatching { resolvedFile.canonicalFile.relativeTo(wsRoot.canonicalFile).path }.getOrDefault(resolved)
                "OK（工作区: $rel）"
            }, onFailure = { "ERROR: ${it.message}" })
        } else {
            ShellAccess.writeFile(resolved, content)
        }
    }

    /** 计算局部替换的 (+added / -removed) 行数净变化（按公共首尾行裁剪后乘以替换次数） */
    internal fun computeEditLineDelta(oldText: String, newText: String, occurrences: Int): Pair<Int, Int> {
        if (occurrences <= 0 || oldText == newText) return 0 to 0
        val oldLines = if (oldText.isEmpty()) emptyList() else oldText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val newLines = if (newText.isEmpty()) emptyList() else newText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var prefix = 0
        val minSize = minOf(oldLines.size, newLines.size)
        while (prefix < minSize && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var suffix = 0
        while (suffix < (minSize - prefix) &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix++
        }
        val removedPer = (oldLines.size - prefix - suffix).coerceAtLeast(0)
        val addedPer = (newLines.size - prefix - suffix).coerceAtLeast(0)
        return (addedPer * occurrences) to (removedPer * occurrences)
    }

    private fun readBoundedFileBytes(file: File, maxBytes: Long): ByteArray? = runCatching {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16_384L).toInt().coerceAtLeast(256))
        val buf = ByteArray(8192)
        var total = 0L
        file.inputStream().use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n.toLong()
                if (total > maxBytes) return@runCatching null
                out.write(buf, 0, n)
            }
        }
        out.toByteArray()
    }.getOrNull()

    private fun looksBinaryBytes(bytes: ByteArray): Boolean {
        val probe = minOf(bytes.size, 4096)
        for (i in 0 until probe) {
            if (bytes[i] == 0.toByte()) return true
        }
        return false
    }

    private fun writeUtf8Atomically(target: File, payload: ByteArray) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent ?: File("."), ".${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payload)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                target.writeBytes(payload)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var searchFrom = 0
        while (true) {
            val idx = haystack.indexOf(needle, searchFrom)
            if (idx < 0) break
            count++
            searchFrom = idx + needle.length
        }
        return count
    }

    internal fun editFileCore(
        rawPath: String?,
        oldText: String?,
        newText: String?,
        replaceAll: Boolean,
        wsRoot: File,
        appDataDir: File?,
        onWorkspaceFileWritten: ((File) -> Unit)? = null,
    ): String {
        val path = rawPath?.trim().orEmpty()
        if (path.isEmpty()) return "ERROR: 缺少 path"
        if (oldText.isNullOrEmpty()) return "ERROR: old_text 不能为空"
        if (newText == null) return "ERROR: 缺少 new_text"

        val resolvedFile = validateAccessPath(path, wsRoot, appDataDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!resolvedFile.exists()) return "ERROR: 文件不存在: $path"
        if (!resolvedFile.isFile) return "ERROR: 目标路径不是普通文件: $path"
        if (!resolvedFile.canRead()) return "ERROR: 无权限读取文件: $path"
        if (resolvedFile.length() > MAX_EDIT_FILE_BYTES) {
            return "ERROR: 文件超过 2MB 上限，不支持局部编辑"
        }

        val rawBytes = readBoundedFileBytes(resolvedFile, MAX_EDIT_FILE_BYTES)
            ?: return "ERROR: 文件超过 2MB 上限或读取失败"
        if (looksBinaryBytes(rawBytes)) {
            return "ERROR: 目标文件疑似二进制文件，不支持文本局部编辑"
        }

        val original = String(rawBytes, Charsets.UTF_8)
        var effectiveOld = oldText
        var effectiveNew = newText
        var count = countOccurrences(original, effectiveOld)
        if (count == 0 && original.contains("\r\n") && !oldText.contains("\r\n") && oldText.contains('\n')) {
            val crlfOld = oldText.replace("\n", "\r\n")
            val crlfCount = countOccurrences(original, crlfOld)
            if (crlfCount > 0) {
                effectiveOld = crlfOld
                effectiveNew = newText.replace("\r\n", "\n").replace("\n", "\r\n")
                count = crlfCount
            }
        }
        if (count == 0) {
            return "ERROR: 未找到匹配的 old_text，请先使用 fs_read 核对文件内容"
        }
        if (count > 1 && !replaceAll) {
            return "ERROR: 匹配到 $count 处，请提供更多上下文或设置 replace_all=true"
        }

        val replaced = if (replaceAll) count else 1
        val projectedChars = original.length.toLong() +
            (effectiveNew.length.toLong() - effectiveOld.length.toLong()) * replaced.toLong()
        if (projectedChars > MAX_EDIT_FILE_BYTES) {
            return "ERROR: 替换后文件大小预计超过 2MB 上限（约 ${projectedChars / 1024} KB），已拒绝以防内存溢出"
        }

        val updated = if (replaceAll) {
            original.replace(effectiveOld, effectiveNew)
        } else {
            original.replaceFirst(effectiveOld, effectiveNew)
        }
        val updatedBytes = updated.toByteArray(Charsets.UTF_8)
        if (updatedBytes.size.toLong() > MAX_EDIT_FILE_BYTES) {
            return "ERROR: 替换后文件超过 2MB 上限（${updatedBytes.size / 1024} KB），已拒绝写入"
        }
        val (added, removed) = computeEditLineDelta(effectiveOld, effectiveNew, replaced)

        return runCatching {
            writeUtf8Atomically(resolvedFile, updatedBytes)
            if (isPathInside(resolvedFile, wsRoot)) {
                onWorkspaceFileWritten?.invoke(resolvedFile)
                val rel = runCatching {
                    resolvedFile.canonicalFile.relativeTo(wsRoot.canonicalFile).path.replace('\\', '/')
                }.getOrDefault(resolvedFile.path)
                "OK（工作区: $rel，+$added / -$removed 行，替换 $replaced 处）"
            } else {
                "OK（外部路径: ${resolvedFile.path}，+$added / -$removed 行，替换 $replaced 处）"
            }
        }.getOrElse { "ERROR: 写入失败: ${it.message}" }
    }

    val fsEdit = ToolDef(
        name = "fs_edit",
        description = "精确局部修改文本文件（查找并替换 old_text 为 new_text，无需整文件覆盖）。参数 path(必填)、old_text(必填，须精确匹配)、new_text(必填)、replace_all(可选，默认 false 仅允许唯一匹配)。",
        parameters = obj {
            put("type", "object")
            put(
                "properties",
                obj {
                    put("path", obj { put("type", "string"); put("description", "目标文件路径（推荐工作区相对路径，或可写绝对路径）") })
                    put("old_text", obj { put("type", "string"); put("description", "待替换的原文精确片段（不可为空）") })
                    put("new_text", obj { put("type", "string"); put("description", "替换后的新文本（传空串可删除匹配片段）") })
                    put("replace_all", obj { put("type", "boolean"); put("description", "是否替换全部匹配项，默认 false（仅唯一匹配）") })
                },
            )
            put(
                "required",
                kotlinx.serialization.json.buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("path"))
                    add(kotlinx.serialization.json.JsonPrimitive("old_text"))
                    add(kotlinx.serialization.json.JsonPrimitive("new_text"))
                },
            )
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val path = cn.adgry.maling.util.JsonArg.string(args, "path")
        val oldText = cn.adgry.maling.util.JsonArg.string(args, "old_text")
        val newText = cn.adgry.maling.util.JsonArg.string(args, "new_text")
        val replaceAll = cn.adgry.maling.util.JsonArg.bool(args, "replace_all") == true
        val wsRoot = workspaceRoot()
        withContext(Dispatchers.IO) {
            editFileCore(
                rawPath = path,
                oldText = oldText,
                newText = newText,
                replaceAll = replaceAll,
                wsRoot = wsRoot,
                appDataDir = appPrivateDataDir(),
                onWorkspaceFileWritten = { written ->
                    runCatching {
                        val sdcard = android.os.Environment.getExternalStorageDirectory()
                        if (isPathInside(written, sdcard)) {
                            android.media.MediaScannerConnection.scanFile(appContext, arrayOf(written.path), null, null)
                        }
                    }
                },
            )
        }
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
        val resolvedFile = validateAccessPath(path, workspaceRoot(), appPrivateDataDir(), allowEmptyAsWorkspace = true)
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        ShellAccess.listDir(resolvedFile.path).take(8000)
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
        val wsRoot = workspaceRoot()
        val resolvedFile = validateAccessPath(path, wsRoot, appPrivateDataDir())
            .getOrElse { return@ToolDef "ERROR: ${it.message}" }
        if (resolvedFile.canonicalFile == wsRoot.canonicalFile) {
            return@ToolDef "ERROR: 禁止删除工作区目录本身"
        }
        ShellAccess.delete(resolvedFile.path)
    }

    // ============ 应用打开 / 导航 ============
    private fun launchExternalPackage(pkg: String): String {
        val cleanPkg = pkg.trim()
        if (cleanPkg.isEmpty()) return "ERROR: 缺少应用包名"
        val intent = appContext.packageManager.getLaunchIntentForPackage(cleanPkg)
            ?: return "ERROR: 未找到可启动的应用: $cleanPkg（可先用 app_list 查询包名）"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(intent)
            "OK: 已启动应用 $cleanPkg"
        }.getOrElse { "ERROR: 启动应用失败: ${it.message}" }
    }

    val appOpen = ToolDef(
        name = "app_open",
        description = "打开应用内页面或启动手机已安装应用。page 可选: terminal(应用内终端), settings(设置), stats(使用统计), plugins(插件), providers(提供商)，也可通过 package 参数传外部应用包名",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("page", obj {
                    put("type", "string")
                    put("description", "应用内页面名(terminal/settings/stats/plugins/providers)或目标应用包名")
                })
                put("package", obj {
                    put("type", "string")
                    put("description", "可选：要启动的外部应用包名（如 com.android.settings）")
                })
            })
        },
        risk = ToolDef.Risk.LOW,
    ) { args ->
        val valid = listOf("terminal", "settings", "stats", "plugins", "providers")
        val pkgArg = (cn.adgry.maling.util.JsonArg.string(args, "package")
            ?: cn.adgry.maling.util.JsonArg.string(args, "pkg"))?.trim().orEmpty()
        val page = cn.adgry.maling.util.JsonArg.string(args, "page")?.trim().orEmpty()
        if (pkgArg.isNotBlank()) {
            return@ToolDef launchExternalPackage(pkgArg)
        }
        if (page.isBlank()) {
            return@ToolDef "ERROR: 缺少 page 或 package 参数"
        }
        if (page in valid) {
            val cb = navigateCallback
            if (cb != null) {
                withContext(Dispatchers.Main) { cb.invoke(page) }
                "OK: 已打开 $page"
            } else {
                val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    intent.putExtra("navigate_page", page)
                    runCatching {
                        appContext.startActivity(intent)
                        "OK: 已唤起应用并请求打开 $page"
                    }.getOrElse { "ERROR: 唤起应用失败: ${it.message}" }
                } else {
                    "ERROR: 界面未就绪且无法唤起应用"
                }
            }
        } else if (page.contains('.')) {
            launchExternalPackage(page)
        } else {
            "ERROR: page 须为 ${valid.joinToString("/")} 或有效应用包名"
        }
    }

    // ============ Shell ============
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
        val rawKey = cn.adgry.maling.util.JsonArg.string(args, "key")
        val value = cn.adgry.maling.util.JsonArg.string(args, "value") ?: ""
        saveMemoryViaRepo(memoryRepo(), rawKey, value)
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
        val key = cn.adgry.maling.util.JsonArg.string(args, "key")
        readMemoryViaRepo(memoryRepo(), key)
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
        val posted = cn.adgry.maling.util.Notify.post(appContext, title, text)
        if (posted) "已发送通知" else "ERROR: 通知权限未授予或系统已禁用通知，请在系统设置中开启通知权限"
    }

    /** 相对路径 → 工作区规范化绝对路径（尊重自定义工作区）；绝对路径也做 canonicalPath 归一 */
    private fun resolvePath(path: String): String = resolvePath(path, workspaceRoot())

    /** 当前工作区根（自定义目录或应用私有） */
    fun workspaceRoot(): File {
        val custom = cn.adgry.maling.data.WorkspaceConfig.dir
        val ws = if (custom.isNotBlank()) File(custom) else File(appContext.filesDir, "workspace")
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
        fsRead, fsWrite, fsEdit, fsList, fsDelete, shellExec, httpRequest, appOpen, linuxExec, sshExec, sshForward,
        memorySave, memoryRead, appList, deviceInfo,
        uiSnapshot, uiTap, uiBack, uiHome, uiScroll, notify,
        skillRead, skillList, RagTools.workspaceRagSearch,
    )

    /** 装配插件工具 */
    fun pluginTools(manifests: List<PluginManifest>): List<ToolDef> =
        manifests.filter { it.enabled }.flatMap { m ->
            m.tools.map { t: PluginTool -> PluginExecutor.toToolDef(t) }
        }
}
