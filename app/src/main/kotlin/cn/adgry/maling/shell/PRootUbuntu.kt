package cn.adgry.maling.shell

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/**
 * 内置 Ubuntu（Operit 同款方案）：PRoot 静态二进制 + Ubuntu rootfs
 * - 无需 root：PRoot 在用户空间做 syscall 翻译
 * - 首次启动解压 rootfs（assets/ubuntu-rootfs.tar.gz → filesDir/ubuntu）
 * - exec(cmd)：proot -r ubuntu 运行任意 Linux 命令（apt/python/gcc…）
 */
object PRootUbuntu {
    private val initLock = Any()

    @Volatile
    private var initialized = false

    internal data class ProbeState(val broken: Boolean, val error: String?)

    fun rootfsDir(ctx: Context): File = File(ctx.filesDir, "ubuntu")

    /** 纯函数状态判定（供设置状态卡、终端和单测共用） */
    internal fun evaluateStatus(
        rootfsBinExists: Boolean,
        prootBinExists: Boolean,
        probe: ProbeState?,
        fatalReason: String?,
    ): Pair<Boolean, String?> {
        val ready = rootfsBinExists && prootBinExists
        return when {
            ready && probe != null && !probe.broken -> true to null
            probe?.broken == true -> false to (probe.error ?: "此设备 ROM 禁用 ptrace（seccomp），PRoot 无法运行——Ubuntu 沙箱在此设备上不可用，Termux 通道不受影响")
            else -> false to fatalReason
        }
    }

    /** 兼容单测/调用方的原子状态判定重载 */
    internal fun evaluateStatus(
        rootfsBinExists: Boolean,
        prootBinExists: Boolean,
        prootBrokenState: Boolean?,
        fatalReason: String?,
        probeError: String? = null,
    ): Pair<Boolean, String?> = evaluateStatus(
        rootfsBinExists = rootfsBinExists,
        prootBinExists = prootBinExists,
        probe = prootBrokenState?.let { ProbeState(broken = it, error = probeError) },
        fatalReason = fatalReason,
    )

    /** 状态透出（v0.4.6）：就绪 / 未初始化 / 失败原因（含 ptrace 物理限制）——设置状态卡与工具报错共用 */
    fun status(ctx: Context): Pair<Boolean, String?> {
        val snapshot = probeState
        return evaluateStatus(
            rootfsBinExists = rootfsDir(ctx).resolve("bin").exists(),
            prootBinExists = File(ctx.filesDir, "proot-bin/proot").exists(),
            probe = snapshot,
            fatalReason = ensureFatal,
        )
    }

    /** 若 rootfs 与 proot 二进制均已解压到磁盘，立即执行一次 ptrace 可用性探测（结果缓存，幂等） */
    fun probe(ctx: Context): Boolean = synchronized(initLock) {
        val root = rootfsDir(ctx)
        val proot = File(ctx.filesDir, "proot-bin/proot")
        if (!root.resolve("bin").exists() || !proot.exists()) return@synchronized false
        ensureProotBinaries(ctx)
        probeProot(ctx, proot.absolutePath, root)
    }

    /** PROOT_LOADER 宿主落盘路径 */
    internal fun prootLoaderFile(ctx: Context): File =
        File(File(ctx.filesDir, "usr"), "libexec/proot/loader")

    /** 确保 PROOT_LOADER 已解压并具备可执行权限（供 PRootUbuntu 与 TermuxRuntime 共用） */
    internal fun ensureProotLoader(ctx: Context): File = synchronized(initLock) {
        val loader = prootLoaderFile(ctx)
        loader.parentFile?.mkdirs()
        if (!loader.exists()) {
            ctx.assets.open("proot/loader").use { input -> loader.outputStream().use { input.copyTo(it) } }
        }
        loader.setExecutable(true, false)
        loader
    }

    /** 确保 proot 二进制、动态依赖库与 PROOT_LOADER 已解压并具备可执行权限 */
    internal fun ensureProotBinaries(ctx: Context) {
        synchronized(initLock) {
            val prootDir = File(ctx.filesDir, "proot-bin").apply { mkdirs() }
            val prootBin = File(prootDir, "proot")
            if (!prootBin.exists()) {
                ctx.assets.open("proot/proot").use { input -> prootBin.outputStream().use { input.copyTo(it) } }
            }
            prootBin.setExecutable(true, false)
            listOf("libtalloc.so.2", "libandroid-shmem.so", "libtermux-exec-ld-preload.so").forEach { lib ->
                val f = File(prootDir, lib)
                if (!f.exists()) runCatching {
                    ctx.assets.open("proot/$lib").use { input -> f.outputStream().use { input.copyTo(it) } }
                }
                if (f.exists()) f.setExecutable(true, false)
            }
            runCatching { ensureProotLoader(ctx) }
        }
    }

    /** v0.4.12：ensure 失败原因查询（供 linuxExec 降级时记录） */
    fun fatalReason(): String = ensureFatal ?: "unknown"

    /** 重试（v0.4.6）：清失败缓存 + readyMark，下次 ensure 重新解压 rootfs（约 1 分钟） */
    fun resetAndRetry(ctx: Context) {
        synchronized(initLock) {
            ensureFatal = null
            probeState = null
            initialized = false
            File(rootfsDir(ctx), ".maling_ready").delete()
        }
    }

    private fun prootTmpDir(ctx: Context): File =
        File(ctx.cacheDir, "proot-tmp").apply { mkdirs() }

    /** 首次解压 proot 二进制 + rootfs（~80MB 解压后），进度回调 0..100 */
    fun ensure(ctx: Context, onProgress: (Int) -> Unit = {}): Boolean {
        if (initialized && rootfsDir(ctx).resolve("bin").exists()) return true
        return synchronized(initLock) {
            if (initialized && rootfsDir(ctx).resolve("bin").exists()) return@synchronized true
            // 失败缓存（进程级）：初始化/解压失败后不再重试——否则每次调用都重解 80MB rootfs
            ensureFatal?.let { return@synchronized false }
            runCatching {
                // proot 二进制 + 依赖库 + PROOT_LOADER（全部自带，不依赖外部 Termux）
                ensureProotBinaries(ctx)
                // rootfs（大文件解压一次）：纯 Java 流式 GZIP+tar，不依赖系统 toybox tar
                // （装机实测 vivo Android 11 上 toybox tar 解压失败 → rootfs 目录空、沙箱从未就绪）
                val root = rootfsDir(ctx)
                val readyMark = File(root, ".maling_ready")
                if (!readyMark.exists() || !root.resolve("bin").exists()) {
                    root.mkdirs()
                    onProgress(5)
                    // v0.4.12 根修：AAPT2 打包会把 .gz 后缀剥掉（解压存成 assets/ubuntu-rootfs.tar，
                    // 装机 open("...tar.gz") 直接 FileNotFoundException → rootfs 从未解压的元凶）。
                    // 嗅探流魔数自适应：1f 8b = gzip 流套 GZIPInputStream，否则当裸 tar
                    // v0.4.12b：AAPT2 会把 .gz 后缀解压重命名（.gz→.tar 剥后缀）——资产改名 .bin 绕开
                    val names = listOf("ubuntu-rootfs.bin", "ubuntu-rootfs.tar.gz", "ubuntu-rootfs.tar")
                    var stream: java.io.InputStream? = null
                    var used = ""
                    for (n in names) {
                        try {
                            stream = ctx.assets.open(n).buffered(); used = n; break
                        } catch (e: java.io.FileNotFoundException) {
                            cn.adgry.maling.util.DebugLog.w("PRoot", "asset '$n' not found, trying next…")
                        }
                    }
                    val raw = stream ?: error("APK 内找不到 Ubuntu rootfs 资产（$names）")
                    cn.adgry.maling.util.DebugLog.i("PRoot", "rootfs asset=$used, 解压到 ${root.absolutePath}")
                    val head = ByteArray(2)
                    runCatching { raw.mark(10); raw.read(head); raw.reset() }
                    val isGzip = head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte()
                    cn.adgry.maling.util.DebugLog.i("PRoot", "magic=${head.joinToString(",") { it.toString() }} gzip=$isGzip")
                    val tarIn: java.io.InputStream = if (isGzip) java.util.zip.GZIPInputStream(raw, 1 shl 16) else raw
                    var entries = 0
                    tarIn.use { ti ->
                        extractTar(ti, root) { done, total ->
                            entries = done
                            onProgress(5 + (90 * done / total.coerceAtLeast(1)))
                        }
                    }
                    cn.adgry.maling.util.DebugLog.i("PRoot", "rootfs 解压完成 entries=$entries, bin exists=${root.resolve("bin").exists()}")
                    if (!root.resolve("bin").exists()) error("rootfs 解压后缺 /bin（entries=$entries）")
                    onProgress(95)
                    readyMark.writeText("ok")
                }
                // resolv.conf（联网）
                runCatching {
                    File(root, "etc").mkdirs()
                    File(root, "etc/resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 8.8.4.4\n")
                }
                initialized = true
                onProgress(100)
                root.resolve("bin").exists()
            }.onFailure {
                ensureFatal = "初始化失败: ${it.message}"
                cn.adgry.maling.util.DebugLog.e("PRoot", "ensure FAILED: ${it.message}", it)
            }.getOrDefault(false)
        }
    }

    /** 原子探测结果缓存：null=未测，否则同时保存 broken 标记与不可用原因 */
    @Volatile
    private var probeState: ProbeState? = null

    /** ensure 失败原因缓存（进程级）：失败后不再重试，避免每次调用重复解压 80MB rootfs */
    @Volatile
    private var ensureFatal: String? = null

    internal fun buildProotEnv(
        env: MutableMap<String, String>,
        tmpDirPath: String,
        loaderPath: String,
        prootLibDir: String,
        termuxLibDir: String,
        existingLdLibraryPath: String? = null,
    ) {
        env["PROOT_TMP_DIR"] = tmpDirPath
        env["PROOT_LOADER"] = loaderPath
        val baseLd = "$prootLibDir:$termuxLibDir"
        env["LD_LIBRARY_PATH"] = if (existingLdLibraryPath.isNullOrBlank()) baseLd else "$baseLd:$existingLdLibraryPath"
    }

    internal fun buildProotExecCommand(
        prootPath: String,
        rootfsPath: String,
        workspacePath: String,
        cacheDirPath: String,
        command: String,
    ): List<String> = listOf(
        prootPath,
        "-r", rootfsPath,
        "-b", "/dev",
        "-b", "/proc",
        "-b", "/sys",
        "-b", "/sdcard",
        "-b", "/data/local/tmp",
        "-b", "$workspacePath:/root/workspace",
        "-b", "$workspacePath:/home/user/workspace",
        "-b", cacheDirPath,
        "-w", "/root/workspace",
        "-0",
        "/usr/bin/env",
        "-i",
        "HOME=/root",
        "PATH=/usr/local/bin:/usr/local/sbin:/usr/bin:/usr/sbin:/bin:/sbin",
        "TERM=xterm-256color",
        "LANG=C.UTF-8",
        "/bin/bash",
        "-c",
        command,
    )

    private fun runProcessWithTimeout(
        pb: ProcessBuilder,
        timeoutSec: Long,
        maxChars: Int,
    ): Pair<Int?, String> {
        val p = pb.start()
        val out = StringBuilder()
        val t = Thread {
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(out) {
                        if (out.length < maxChars) out.append(line).append('\n')
                    }
                }
            } catch (_: InterruptedIOException) {
            } catch (_: IOException) {
            }
        }.apply {
            isDaemon = true
            start()
        }
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) {
            p.destroyForcibly()
            if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            t.join(500)
            return null to synchronized(out) { out.toString() }
        }
        val code = p.exitValue()
        t.join(500)
        return code to synchronized(out) { out.toString() }
    }

    /** 探测 proot 真实可用性：需 rootfs 就绪后跑 /bin/true（--version 不触发 ptrace，测不出 seccomp） */
    private fun probeProot(ctx: Context, proot: String, root: File): Boolean {
        probeState?.let { return !it.broken }
        return synchronized(initLock) {
            probeState?.let { return@synchronized !it.broken }
            val prootLibDir = File(ctx.filesDir, "proot-bin").absolutePath
            val termuxLib = File(File(ctx.filesDir, "usr"), "lib").absolutePath
            val loaderPath = ensureProotLoader(ctx).absolutePath
            var probeVerdict = "unknown"
            var probeCode = -1
            val ok = runCatching {
                val pb = ProcessBuilder(proot, "-r", root.absolutePath, "-b", "/dev", "-b", "/proc", "/bin/true")
                    .redirectErrorStream(true).apply {
                        buildProotEnv(
                            env = environment(),
                            tmpDirPath = prootTmpDir(ctx).absolutePath,
                            loaderPath = loaderPath,
                            prootLibDir = prootLibDir,
                            termuxLibDir = termuxLib,
                        )
                    }
                // v0.4.12 用户要求：proot 原始返回数据全量进日志（stdout+stderr+exit code）
                val (exitCode, out) = runProcessWithTimeout(pb, timeoutSec = 20L, maxChars = 2000)
                val code = exitCode ?: -1
                probeCode = code
                val verdict = when {
                    code == 0 -> "OK"
                    code == 159 -> "SIGSYS(159): ROM seccomp 禁 ptrace"
                    code == 13 -> "SIGPIPE?"
                    code == 139 -> "SIGSEGV: proot 崩溃（版本/ABI 问题）"
                    code == 127 -> "rootfs 缺 /bin/true（rootfs 未解压或损坏）"
                    code == -1 -> "20s 超时（挂死）"
                    else -> "exit=$code"
                }
                probeVerdict = verdict
                cn.adgry.maling.util.DebugLog.i("PRoot", "probe raw exit=$code verdict=$verdict output=[${out.replace("\n", " | ").take(400)}]")
                code == 0
            }.getOrElse { err ->
                probeVerdict = err.message ?: "启动失败"
                false
            }
            val nextState = if (ok) {
                ProbeState(broken = false, error = null)
            } else {
                val err = if (probeCode == 159) {
                    "此设备 ROM 禁用 ptrace（seccomp），PRoot 无法运行——Ubuntu 沙箱在此设备上不可用，Termux 通道不受影响"
                } else {
                    "PRoot 运行环境初始化失败（$probeVerdict），已降级 Termux/本地沙箱"
                }
                ProbeState(broken = true, error = err)
            }
            probeState = nextState
            if (!ok) cn.adgry.maling.util.DebugLog.w("PRoot", "probe failed → ${ensureFatalOrProbeHint(root)}")
            ok
        }
    }
    private fun ensureFatalOrProbeHint(root: File): String =
        if (!root.resolve("bin").exists()) "rootfs 未就绪（${ensureFatal ?: "bin 缺失"}）" else (probeState?.error ?: "ROM ptrace 限制或 proot 环境问题")

    /** 在 Ubuntu 内执行命令（PRoot 用户空间） */
    fun exec(ctx: Context, command: String, timeoutSec: Int = 150): String {
        val root = rootfsDir(ctx)
        val proot = File(ctx.filesDir, "proot-bin/proot").absolutePath
        val termuxLib = File(ctx.filesDir, "usr/lib").absolutePath
        val ws = cn.adgry.maling.tools.BuiltinTools.workspaceRoot().absolutePath
        File(root, "root/workspace").mkdirs()
        File(root, "home/user/workspace").mkdirs()
        return runCatching {
            // 前置探测：seccomp 设备直接给明确死因，不再让模型反复撞 execve Permission denied
            if (!probeProot(ctx, proot, root)) {
                return "ERROR: ${probeState?.error ?: "Ubuntu 沙箱在本机不可用，命令可改用 Termux/本地沙箱执行"}"
            }
            val pb = ProcessBuilder(
                buildProotExecCommand(
                    prootPath = proot,
                    rootfsPath = root.absolutePath,
                    workspacePath = ws,
                    cacheDirPath = ctx.cacheDir.absolutePath,
                    command = command,
                ),
            )
            val prootLibDir = File(ctx.filesDir, "proot-bin").absolutePath
            val loaderPath = prootLoaderFile(ctx).absolutePath
            pb.redirectErrorStream(true).apply {
                // proot-bin 优先：proot 自身动态依赖 talloc/shmem/termux-exec 全部自带
                buildProotEnv(
                    env = environment(),
                    tmpDirPath = prootTmpDir(ctx).absolutePath,
                    loaderPath = loaderPath,
                    prootLibDir = prootLibDir,
                    termuxLibDir = termuxLib,
                    existingLdLibraryPath = System.getenv("LD_LIBRARY_PATH"),
                )
                environment()["PATH"] = File(ctx.filesDir, "usr/bin").absolutePath + ":/system/bin:/system/xbin"
            }
            val (code, out) = runProcessWithTimeout(pb, timeoutSec = timeoutSec.toLong(), maxChars = 60_000)
            if (code == null) {
                return "ERROR: 命令超时（${timeoutSec}s，已终止）。长任务请让命令自身后台化（nohup … &）后轮询输出文件"
            }
            // 空输出带 exit code：明确告知命令已执行完，避免模型误判失败而重复执行
            out.ifBlank { "(exit=$code，无标准输出)" }
        }.getOrElse { "ERROR: " + (it.message ?: "未知") }
    }

    /**
     * 纯 Java tar 解压（ustar + GNU 长名 'L'/'K' 扩展）：
     * - 跳过设备文件/fifo（rootfs 里 /dev 条目在非 root 下 mknod 必失败）
     * - symlink 用 Os.symlink；目录与普通文件按 mode 设权
     * - 条目名含 ".." 跳过（防路径逃逸）
     */
    private fun extractTar(input: java.io.InputStream, destRoot: File, onProgress: (Int, Int) -> Unit) {
        val header = ByteArray(512)
        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        var entries = 0
        while (true) {
            var off = 0
            while (off < 512) {
                val n = input.read(header, off, 512 - off)
                if (n < 0) { if (off == 0) return; error("tar 头截断") }
                off += n
            }
            if (header.all { it == 0.toByte() }) return  // 结束块
            fun str(a: Int, b: Int) = String(header, a, b - a, Charsets.UTF_8).trimEnd('\u0000', ' ')
            fun oct(a: Int, b: Int): Long {
                val raw = String(header, a, b - a, Charsets.UTF_8).trimEnd('\u0000', ' ')
                return if (raw.isEmpty()) 0L else runCatching { java.lang.Long.parseLong(raw.trim(), 8) }.getOrDefault(0L)
            }
            val type = header[156]
            val size = oct(124, 136)
            var name = str(0, 100)
            val prefix = str(345, 500)
            if (prefix.isNotEmpty()) name = "$prefix/$name"
            val data = ByteArray(size.toInt())
            var rd = 0
            while (rd < size) {
                val n = input.read(data, rd, (size - rd).toInt())
                if (n < 0) error("tar 数据截断: $name")
                rd += n
            }
            val pad = ((512 - (size % 512)) % 512).toInt()  // v0.4.13 修 off-by-one：511 使每 entry 少读 1 字节 → 全流错位
            if (pad > 0) {
                val skip = ByteArray(pad)
                var sk = 0
                while (sk < pad) {
                    val n = input.read(skip, sk, pad - sk)
                    if (n < 0) break
                    sk += n
                }
            }
            when (type) {
                'L'.code.toByte() -> { pendingLongName = String(data, Charsets.UTF_8).trimEnd('\u0000', ' '); continue }
                'K'.code.toByte() -> { pendingLongLink = String(data, Charsets.UTF_8).trimEnd('\u0000', ' '); continue }
            }
            val realName = pendingLongName ?: name
            val linkTarget = pendingLongLink ?: str(157, 257)
            pendingLongName = null; pendingLongLink = null
            if (realName.contains("..")) continue
            val out = File(destRoot, realName.removePrefix("./"))
            when (type) {
                '5'.code.toByte() -> out.mkdirs()
                '2'.code.toByte() -> runCatching {
                    out.parentFile?.mkdirs()
                    java.nio.file.Files.deleteIfExists(out.toPath())
                    java.nio.file.Files.createSymbolicLink(out.toPath(), java.nio.file.Paths.get(linkTarget))
                }
                '0'.code.toByte(), 0.toByte() -> {
                    out.parentFile?.mkdirs()
                    out.writeBytes(data)
                    runCatching { out.setExecutable(true, false) }
                }
                else -> { /* '1' hardlink/'3' char/'4' block/'6' fifo：跳过 */ }
            }
            entries++
            if (entries and 0x3F == 0) onProgress(entries, entries + 64)
        }
    }
}
