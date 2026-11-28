package cn.adgry.maling.shell

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.nio.file.Files

/**
 * Termux 原生沙盒（双保险架构）：
 * - 主 shell：静态 busybox（musl 三件套：busybox+ld-musl+libc.musl，零外部依赖）
 *   → 任何设备都能跑（不依赖 bootstrap 的动态库完整性）
 * - 完整环境：Termux 官方 bootstrap（bash/apt 工具链）
 *   bash 若缺库（如 readline），提示用户联网 apt 补包，不影响 busybox sh
 * - exec 走 ld-musl 显式加载 busybox（设备无 /lib/ld-musl，必须 loader 起步）
 */
object TermuxRuntime {

    @Volatile
    private var ready = false

    @Volatile
    var lastError: String = ""

    fun prefix(context: Context): File = File(context.filesDir, "termux/usr")

    fun busybox(context: Context): File = File(prefix(context), "bin/busybox_static")

    fun muslDir(context: Context): File = File(prefix(context), "musl-lib")

    fun bash(context: Context): File = File(prefix(context), "bin/bash")

    fun isReady(context: Context): Boolean =
        (busybox(context).isFile && busybox(context).canExecute()) ||
            File(prefix(context), "bin/busybox").let { it.isFile && it.canExecute() } ||
            bash(context).let { it.isFile && it.canExecute() }

    /** 解压并赋权 busybox + musl loader 三件套（幂等，防止 staleBootstrap 清理后丢失） */
    private fun ensureBusyboxBundle(context: Context) {
        val usr = prefix(context)
        val bb = busybox(context)
        val mDir = muslDir(context)
        mDir.mkdirs()
        File(usr, "bin").mkdirs()
        if (!bb.isFile) {
            context.assets.open("busybox").use { i -> bb.outputStream().use { o -> i.copyTo(o) } }
        }
        bb.setExecutable(true, false)
        for (n in listOf("ld-musl-aarch64.so.1", "libc.musl-aarch64.so.1")) {
            val f = File(mDir, n)
            if (!f.isFile) {
                context.assets.open("busybox_lib/$n").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            }
            f.setExecutable(true, false)
        }
    }

    @Synchronized
    fun ensure(context: Context): Boolean {
        if (ready && isReady(context)) return true
        val usr = prefix(context)
        val marker = File(usr.parentFile, ".installed")
        try {
            // 先检测旧版损坏 bootstrap 并清理，避免后面刚解压的 busybox/musl-lib 被 deleteRecursively 清空
            val staleBootstrap = marker.exists() && marker.readText().trim() != "bootstrap-2"
            if (staleBootstrap) {
                cn.adgry.maling.util.DebugLog.w("Termux", "bootstrap v1 detected (corrupted ELF by old repairBootstrap) — wiping and re-extracting")
                usr.deleteRecursively()
                marker.delete()
                File(usr.parentFile, ".bootstrap-fixed").delete()
                File(usr.parentFile, ".bootstrap-fixed-2").delete()
            }

            // ---- 1. busybox 三件套（零依赖主 shell） ----
            ensureBusyboxBundle(context)
            if (!isReady(context)) {
                lastError = "busybox 解压失败"
                return false
            }

            // ---- 2. bootstrap 完整环境（可失败，不阻塞 busybox） ----
            if (!marker.exists() && !bash(context).isFile) {
                try {
                    val tmp = File(context.cacheDir, "bootstrap.zip")
                    context.assets.open("termux-bootstrap.zip").use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    val usrCanon = usr.canonicalPath.trimEnd(File.separatorChar)
                    java.util.zip.ZipFile(tmp).use { zf ->
                        val entries = zf.entries()
                        while (entries.hasMoreElements()) {
                            val e = entries.nextElement()
                            val cleanName = e.name.replace('\\', '/').trimStart('/')
                            if (cleanName.isEmpty() || cleanName.split('/').any { it == ".." }) continue
                            val out = File(usr, cleanName)
                            val outCanon = runCatching { out.canonicalPath }.getOrNull() ?: continue
                            if (outCanon != usrCanon && !outCanon.startsWith(usrCanon + File.separator)) continue
                            if (e.isDirectory) {
                                out.mkdirs()
                            } else {
                                out.parentFile?.mkdirs()
                                if (!out.exists()) {
                                    zf.getInputStream(e).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                                    out.setReadable(true, false)
                                }
                            }
                        }
                    }
                    File(usr, "bin").listFiles()?.forEach { if (it.isFile) it.setExecutable(true, false) }
                    tmp.delete()
                    marker.writeText("bootstrap-2")
                } catch (_: Exception) {
                    if (bash(context).isFile) bash(context).setExecutable(true, false)
                } finally {
                    // 无论 bootstrap 成功或失败都再次确保 busybox 三件套完好
                    runCatching { ensureBusyboxBundle(context) }
                }
            }
            repairSymlinks(context)
            runCatching { repairBootstrap(context, usr) }
                .onFailure { cn.adgry.maling.util.DebugLog.e("Termux", "repairBootstrap failed", it) }
            ready = isReady(context)
            lastError = if (ready) "" else "busybox 与 bash 均不可执行"
            return ready
        } catch (e: Exception) {
            lastError = "初始化异常: ${e.message}"
            return false
        }
    }

    /**
     * 搬迁修复（幂等）：
     * - shebang/正文硬编码 /data/data/com.termux → 实际 prefix
     * - 权限保底：bin、lib/apt/methods、libexec 全可执行
     * - apt.conf 与 sources.list（首次写入，不覆盖用户自定义源配置）
     * - var/lib/apt、var/lib/dpkg、var/cache/apt 骨架
     * - GPG keyring 从 assets/termux-extra 落地
     * - 断链修复 bzcmp→bzdiff、bzless→bzmore、zipinfo→unzip（使用正确目标名与绝对链接路径）
     */
    private fun repairBootstrap(context: Context, usr: File) {
        val fixedMark = File(usr.parentFile, ".bootstrap-fixed-2")
        val oldPrefix = "/data/data/com.termux/files/usr"
        val p = usr.absolutePath
        var fixedScripts = 0

        // 1) 文本路径迁移：bin/ etc/ share/ libexec/ 下非 ELF、非符号链接、<2MB 的文本文件
        if (!fixedMark.exists()) {
            listOf("bin", "etc", "share", "libexec").forEach { sub ->
                val dir = File(usr, sub)
                if (!dir.isDirectory) return@forEach
                dir.walkTopDown().forEach { f ->
                    if (!f.isFile || f.length() > 2_000_000) return@forEach
                    if (Files.isSymbolicLink(f.toPath())) return@forEach
                    runCatching {
                        val head = ByteArray(4)
                        val isElf = f.inputStream().use { ins ->
                            val n = ins.read(head)
                            n >= 4 && head[0] == 0x7f.toByte() && head[1] == 'E'.code.toByte() && head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()
                        }
                        if (isElf) return@runCatching
                        val text = f.readText()
                        if (text.contains(oldPrefix)) {
                            f.writeText(text.replace(oldPrefix, p))
                            fixedScripts++
                        }
                    }
                }
            }
        }

        // 2) 权限保底：bin、lib/apt/methods、libexec（及 applets）全可执行
        listOf("bin", "lib/apt/methods", "libexec", "bin/applets").forEach { sub ->
            val dir = File(usr, sub)
            if (!dir.isDirectory) return@forEach
            dir.walkTopDown().filter { it.isFile }.forEach { it.setExecutable(true, false) }
        }

        // 3) apt.conf 与 sources.list：仅在缺失或前缀变化时初始化，保留用户自定义修改
        val aptEtc = File(usr, "etc/apt").apply { mkdirs() }
        val aptConfFile = File(aptEtc, "apt.conf")
        val needWriteAptConf = !aptConfFile.exists() || !fixedMark.exists() ||
            !runCatching { aptConfFile.readText().contains(p) }.getOrDefault(false)
        if (needWriteAptConf) {
            aptConfFile.writeText(
                "Acquire::Languages \"none\";\n" +
                    "APT::Get::Install-Recommends \"false\";\n" +
                    "APT::Sandbox::User \"root\";\n" +
                    "Dir::State \"$p/var/lib/apt\";\n" +
                    "Dir::State::status \"$p/var/lib/dpkg/status\";\n" +
                    "Dir::Cache \"$p/var/cache/apt\";\n" +
                    "Dir::Etc \"$p/etc/apt\";\n" +
                    "Dir::Etc::main \"$p/etc/apt/apt.conf\";\n" +
                    "Dir::Etc::parts \"$p/etc/apt/apt.conf.d\";\n" +
                    "Dir::Etc::sourceparts \"$p/etc/apt/sources.list.d\";\n" +
                    "Dir::Etc::sourcelist \"$p/etc/apt/sources.list\";\n" +
                    "Dir::Bin::methods \"$p/lib/apt/methods\";\n" +
                    "Dir::Bin::dpkg \"$p/bin/dpkg\";\n" +
                    "Dir::Bin::gzip \"$p/bin/gzip\";\n" +
                    "Dir::Bin::tar \"$p/bin/tar\";\n" +
                    "Dir::Bin::apt-key \"$p/bin/apt-key\";\n" +
                    "Dir::Bin::gpgv \"$p/bin/gpgv\";\n" +
                    "Dir::Bin::gpg \"$p/bin/gpg\";\n" +
                    "DPkg::Options { \"--root=$p\"; \"--admindir=$p/var/lib/dpkg\"; \"--log=$p/var/log/dpkg.log\"; };\n",
            )
        }
        val sourcesListFile = File(aptEtc, "sources.list")
        if (!sourcesListFile.exists()) {
            sourcesListFile.writeText("deb https://packages.termux.dev/apt/termux-main stable main\n")
        }

        // 4) dpkg / apt 目录骨架
        listOf(
            "var/lib/apt/lists/partial", "var/cache/apt/archives/partial",
            "var/lib/dpkg/updates", "var/lib/dpkg/info", "var/lib/dpkg/triggers",
            "var/log", "var/tmp",
        ).forEach { File(usr, it).mkdirs() }
        listOf("var/lib/apt/lists/lock", "var/cache/apt/archives/lock").forEach {
            val f = File(usr, it); if (!f.exists()) f.writeText("")
        }
        File(usr, "var/lib/dpkg/status").let { if (!it.exists()) it.writeText("") }
        File(usr, "var/lib/dpkg/available").let { if (!it.exists()) it.writeText("") }
        File(usr, "var/lib/dpkg/arch").let { if (!it.exists()) it.writeText("aarch64\n") }

        // 5) GPG keyring（assets/termux-extra 真身文件，不走软链）
        runCatching {
            val kgDir = File(aptEtc, "trusted.gpg.d").apply { mkdirs() }
            context.assets.list("termux-extra/etc/apt/trusted.gpg.d")?.forEach { name ->
                val f = File(kgDir, name)
                if (!f.exists()) context.assets.open("termux-extra/etc/apt/trusted.gpg.d/$name").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            }
        }

        // 6) 断链修复：使用相对同目录目标名 + 绝对链接路径（修原 Os.symlink("bin/bzdiff", "bin/bzcmp") EROFS + 错目标 bug）
        listOf("bin/bzdiff" to "bin/bzcmp", "bin/bzmore" to "bin/bzless", "bin/unzip" to "bin/zipinfo").forEach { (src, ln) ->
            val target = File(usr, src)
            val link = File(usr, ln)
            if (target.isFile && !Files.isSymbolicLink(link.toPath())) {
                runCatching {
                    if (link.exists()) link.delete()
                    link.parentFile?.mkdirs()
                    android.system.Os.symlink(target.name, link.absolutePath)
                }
            }
        }

        fixedMark.writeText("fixed-2 scripts=$fixedScripts")
        cn.adgry.maling.util.DebugLog.i("Termux", "repairBootstrap done scripts=$fixedScripts")
    }

    /** 按 SYMLINKS.txt（目标←相对路径）补全符号链接，Java 层实现，不依赖 shell；返回新建数量 */
    fun repairSymlinks(context: Context): Int {
        val usr = prefix(context)
        if (File(usr, "lib/libreadline.so.8").exists()) return 0
        if (!bash(context).isFile) return 0
        var created = 0
        val usrCanon = usr.canonicalPath.trimEnd(File.separatorChar)
        runCatching {
            java.util.zip.ZipInputStream(context.assets.open("termux-bootstrap.zip").buffered()).use { zin ->
                var entry = zin.nextEntry
                while (entry != null) {
                    if (entry.name == "SYMLINKS.txt") {
                        String(zin.readBytes(), Charsets.UTF_8).lineSequence().forEach { line ->
                            val idx = line.indexOf('←')
                            if (idx <= 0) return@forEach
                            val target = line.substring(0, idx)
                            val relLink = line.substring(idx + 1).replace('\\', '/').trimStart('/')
                            if (relLink.isEmpty() || relLink.split('/').any { it == ".." }) return@forEach
                            val link = File(usr, relLink)
                            val linkParentCanon = runCatching { link.parentFile?.canonicalPath }.getOrNull() ?: return@forEach
                            if (linkParentCanon != usrCanon && !linkParentCanon.startsWith(usrCanon + File.separator)) return@forEach
                            if (Files.isSymbolicLink(link.toPath())) return@forEach
                            if (link.isFile && link.length() == 0L) link.delete()
                            if (link.exists()) return@forEach
                            link.parentFile?.mkdirs()
                            runCatching { android.system.Os.symlink(target, link.absolutePath); created++ }
                        }
                        break
                    }
                    entry = zin.nextEntry
                }
            }
        }.onFailure { cn.adgry.maling.util.DebugLog.e("Termux", "repairSymlinks failed", it) }
        cn.adgry.maling.util.DebugLog.i("Termux", "repairSymlinks created=$created readline=${File(usr, "lib/libreadline.so.8").exists()}")
        return created
    }

    /** bash 可跑则提示（可选） */
    fun bashReady(context: Context): Boolean = runCatching {
        val p = execBlocking(context, "command -v bash >/dev/null && bash -c 'echo ok'", 8)
        p.contains("ok")
    }.getOrDefault(false)

    /** bash 通道在本机不可用（ROM 禁 exec 应用数据目录二进制）：进程级缓存，避免每次调用重复撞墙 */
    @Volatile private var bashBlockedByRom = false

    @Volatile private var prootOk: Boolean? = null
    private val prootProbeLock = Any()
    private fun prootTmpDir(context: Context): File =
        File(context.cacheDir, "proot-tmp").apply { mkdirs() }

    internal fun buildProotProbeCommand(prootPath: String, usrDir: File): List<String>? {
        val probeArgs = when {
            File(usrDir, "bin/true").exists() -> listOf("/bin/true")
            File(usrDir, "bin/sh").exists() -> listOf("/bin/sh", "-c", "true")
            else -> return null
        }
        return listOf(
            prootPath,
            "-r", usrDir.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/system",
        ) + probeArgs
    }

    /** 构建 proot 包装执行 argv（直传 ProcessBuilder，彻底消除含空格/引号工作区路径注入与断链，bash 缺失时走 ld-musl+busybox） */
    internal fun buildProotWrapCommand(
        prootPath: String,
        usrPath: String,
        workspacePath: String,
        workDir: String,
        bashPath: String?,
        loaderPath: String,
        busyboxPath: String,
        wrappedCommand: String,
    ): List<String> = buildList {
        add(prootPath)
        add("-b"); add("$usrPath:/data/data/com.termux/files/usr")
        add("-b"); add("/dev")
        add("-b"); add("/proc")
        add("-b"); add("$workspacePath:/workspace")
        add("-w"); add(workDir)
        if (!bashPath.isNullOrBlank()) {
            add(bashPath)
            add("-c")
            add(wrappedCommand)
        } else {
            add(loaderPath)
            add(busyboxPath)
            add("sh")
            add("-c")
            add(wrappedCommand)
        }
    }

    private fun ensureHomeWorkspaceLink(homeDir: File, workspacePath: String) {
        runCatching {
            homeDir.mkdirs()
            val link = File(homeDir, "workspace")
            val linkPath = link.toPath()
            if (Files.isSymbolicLink(linkPath)) {
                val cur = runCatching { Files.readSymbolicLink(linkPath).toString() }.getOrNull()
                if (cur == workspacePath) return
                Files.deleteIfExists(linkPath)
            } else if (link.exists()) {
                return
            }
            android.system.Os.symlink(workspacePath, link.absolutePath)
        }
    }

    private fun prootUsable(context: Context): Boolean {
        prootOk?.let { return it }
        return synchronized(prootProbeLock) {
            prootOk?.let { return@synchronized it }
            val ok = runCatching {
                PRootUbuntu.ensureProotBinaries(context)
                val usr = prefix(context)
                val proot = File(context.filesDir, "proot-bin/proot").absolutePath
                val cmd = buildProotProbeCommand(proot, usr) ?: return@runCatching false
                val libs = File(context.filesDir, "proot-bin").absolutePath + ":" + File(usr, "lib").absolutePath
                val loaderPath = PRootUbuntu.ensureProotLoader(context).absolutePath
                val p = ProcessBuilder(cmd)
                    .redirectErrorStream(true).apply {
                        environment()["PROOT_TMP_DIR"] = prootTmpDir(context).absolutePath
                        environment()["PROOT_LOADER"] = loaderPath
                        environment()["LD_LIBRARY_PATH"] = libs
                    }.start()
                try {
                    val drainOut = StringBuilder()
                    val readerThread = Thread {
                        try {
                            p.inputStream.bufferedReader().forEachLine { line ->
                                synchronized(drainOut) {
                                    if (drainOut.length < 2000) drainOut.appendLine(line)
                                }
                            }
                        } catch (_: java.io.InterruptedIOException) {
                        } catch (_: java.io.IOException) {
                        }
                    }.apply {
                        isDaemon = true
                        start()
                    }
                    val done = p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)
                    if (!done) {
                        p.destroyForcibly()
                        p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    readerThread.join(500)
                    done && p.exitValue() == 0
                } finally {
                    if (p.isAlive) p.destroyForcibly()
                }
            }.getOrDefault(false)
            prootOk = ok
            cn.adgry.maling.util.DebugLog.i("Termux", "proot probe: ${if (ok) "OK" else "BLOCKED (ROM 禁 ptrace?)"}")
            ok
        }
    }

    internal fun shouldFallbackToBusybox(
        usingBash: Boolean,
        forceBusybox: Boolean,
        launchError: Throwable? = null,
        rawOutput: String? = null,
        bashPath: String = "",
    ): Boolean {
        if (forceBusybox) return false
        if (usingBash && launchError is java.io.IOException) return true
        return rawOutput != null &&
            bashPath.isNotEmpty() &&
            rawOutput.contains("inaccessible or not found") &&
            rawOutput.contains(bashPath)
    }

    suspend fun exec(
        context: Context,
        command: String,
        timeoutSec: Long = 30,
        cwd: String? = null,
        forceBusybox: Boolean = false,
        stdin: String? = null,
    ): String = runInterruptible(Dispatchers.IO) {
        execBlocking(context, command, timeoutSec, cwd, forceBusybox, stdin)
    }

    private fun execBlocking(
        context: Context,
        command: String,
        timeoutSec: Long = 30,
        cwd: String? = null,
        forceBusybox: Boolean = false,
        stdin: String? = null,
    ): String {
        if (!ensure(context)) return "ERROR(termux): 引擎未就绪（$lastError）"
        val usr = prefix(context)
        val loader = File(muslDir(context), "ld-musl-aarch64.so.1").absolutePath
        val bb = busybox(context).absolutePath
        val ws = cn.adgry.maling.tools.BuiltinTools.workspaceRoot().absolutePath
        val workDir = if (cwd != null && File(cwd).isDirectory()) cwd else ws
        val wrapped = "cd ${ShellAccess.shellQuote(workDir)} 2>/dev/null; $command"
        val aptLike = Regex("\\b(apt|apt-get|apt-cache|dpkg|pkg)\\b").containsMatchIn(command)
        var useProotWrap = false
        if (aptLike) {
            runCatching { PRootUbuntu.ensureProotBinaries(context) }
            val prootBin = File(context.filesDir, "proot-bin/proot")
            useProotWrap = prootBin.exists() && prootUsable(context)
            if (!useProotWrap) cn.adgry.maling.util.DebugLog.w("Termux", "apt 命令但 proot 不可用（二进制缺失或 ROM 禁 ptrace），直跑")
        }
        var process: Process? = null
        return try {
            val bash = File(usr, "bin/bash")
            val bashUsable = !forceBusybox && !bashBlockedByRom &&
                bash.exists() && File(usr, "lib/libreadline.so.8").exists()
            val usingBash = !useProotWrap && bashUsable
            val pb = when {
                useProotWrap -> {
                    val proot = File(context.filesDir, "proot-bin/proot").absolutePath
                    ProcessBuilder(
                        buildProotWrapCommand(
                            prootPath = proot,
                            usrPath = usr.absolutePath,
                            workspacePath = ws,
                            workDir = workDir,
                            bashPath = if (bashUsable) bash.absolutePath else null,
                            loaderPath = loader,
                            busyboxPath = bb,
                            wrappedCommand = wrapped,
                        ),
                    )
                }
                usingBash ->
                    ProcessBuilder(bash.absolutePath, "-c", wrapped)
                else -> {
                    if (!forceBusybox) cn.adgry.maling.util.DebugLog.w("Termux", "bash skipped (exists=${bash.exists()}, readline=${File(usr, "lib/libreadline.so.8").exists()}), fallback to busybox sh")
                    ProcessBuilder(loader, bb, "sh", "-c", wrapped)
                }
            }
            val homeDir = File(usr, "home")
            ensureHomeWorkspaceLink(homeDir, ws)
            pb.redirectErrorStream(true).apply {
                val env = environment()
                env["PATH"] = File(usr, "bin").absolutePath + ":/system/bin:/system/xbin"
                env["PREFIX"] = usr.absolutePath
                env["LD_LIBRARY_PATH"] = File(context.filesDir, "proot-bin").absolutePath + ":" + File(usr, "lib").absolutePath
                env["PROOT_TMP_DIR"] = prootTmpDir(context).absolutePath
                if (useProotWrap) {
                    runCatching { env["PROOT_LOADER"] = PRootUbuntu.ensureProotLoader(context).absolutePath }
                }
                env["HOME"] = homeDir.absolutePath
                env["TMPDIR"] = File(usr, "tmp").apply { mkdirs() }.absolutePath
                env["LANG"] = "en_US.UTF-8"
                env["TERM"] = "xterm-256color"
                val cert = File(usr, "etc/tls/cert.pem")
                if (cert.isFile) {
                    env["CURL_CA_BUNDLE"] = cert.absolutePath
                    env["GIT_SSL_CAINFO"] = cert.absolutePath
                }
            }
            val p = try {
                pb.start()
            } catch (e: java.io.IOException) {
                if (shouldFallbackToBusybox(usingBash = usingBash, forceBusybox = forceBusybox, launchError = e)) {
                    bashBlockedByRom = true
                    cn.adgry.maling.util.DebugLog.w("Termux", "bash launch IOException (${e.message}) — caching and retrying via busybox loader")
                    return execBlocking(context, command, timeoutSec, cwd, forceBusybox = true, stdin = stdin)
                }
                throw e
            }
            process = p
            if (stdin != null) {
                Thread {
                    runCatching {
                        p.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) }
                    }
                }.apply { isDaemon = true; start() }
            } else {
                runCatching { p.outputStream.close() }
            }
            val out = StringBuilder()
            val t = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(out) { if (out.length < 100_000) out.appendLine(line) }
                    }
                } catch (_: java.io.InterruptedIOException) {
                } catch (_: java.io.IOException) {
                } catch (_: Throwable) {
                }
            }
            t.isDaemon = true
            t.start()
            val done = p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) {
                p.destroyForcibly()
                if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
                return "ERROR: 命令超时（${timeoutSec}s，已终止）。长任务请让命令自身后台化（nohup … &）后轮询输出文件"
            }
            val code = p.exitValue()
            t.join(500)
            val raw = synchronized(out) { out.toString() }.ifBlank { "(exit=$code，无标准输出)" }
            if (shouldFallbackToBusybox(usingBash = usingBash, forceBusybox = forceBusybox, rawOutput = raw, bashPath = bash.absolutePath)) {
                bashBlockedByRom = true
                cn.adgry.maling.util.DebugLog.w("Termux", "bash blocked by ROM (exec of app-data binary denied) — caching and retrying via busybox loader")
                return execBlocking(context, command, timeoutSec, cwd, forceBusybox = true, stdin = stdin)
            }
            raw
        } catch (e: InterruptedException) {
            process?.destroyForcibly()
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            "ERROR(termux): ${e.message}"
        } finally {
            process?.let { proc ->
                if (proc.isAlive) {
                    proc.destroyForcibly()
                    runCatching { proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
                }
            }
        }
    }
}
