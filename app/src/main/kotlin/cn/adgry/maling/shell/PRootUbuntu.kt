package cn.adgry.maling.shell

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/**
 * 内置 Ubuntu（Operit 同款方案）：PRoot 静态二进制 + Ubuntu rootfs
 * - 无需 root：PRoot 在用户空间做 syscall 翻译
 * - 首次启动解压 rootfs（assets/ubuntu-rootfs.tar.gz → filesDir/ubuntu）
 * - exec(cmd)：proot -r ubuntu 运行任意 Linux 命令（apt/python/gcc…）
 */
object PRootUbuntu {
    private val initLock = Any()

    private const val READY_MARKER = ".maling_ready"
    private const val PROBE_OK_MARKER = ".maling_proot_ok"
    private const val PROBE_BROKEN_MARKER = ".maling_proot_broken"

    @Volatile
    private var initialized = false

    internal data class ProbeState(val broken: Boolean, val error: String?)

    fun rootfsDir(ctx: Context): File = File(ctx.filesDir, "ubuntu")

    /** 构建国内可达优先的 /etc/resolv.conf（含阿里 DNS / 腾讯 DNSPod / Google DNS） */
    internal fun buildResolvConf(systemDns: List<String> = emptyList()): String {
        val servers = LinkedHashSet<String>()
        systemDns.map { it.trim() }.filter { it.isNotEmpty() }.forEach { servers.add(it) }
        servers.add("223.5.5.5")
        servers.add("119.29.29.29")
        servers.add("8.8.8.8")
        return servers.joinToString("\n", postfix = "\n") { "nameserver $it" }
    }

    private fun readSystemDns(ctx: Context): List<String> = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching emptyList()
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return@runCatching emptyList()
        lp.dnsServers.mapNotNull { it.hostAddress }.filter { it.isNotBlank() && !it.contains(':') }
    }.getOrDefault(emptyList())

    /** 从磁盘 marker 读取冷启动后的持久化探测状态，避免仅依赖易失内存变量 */
    internal fun readDiskProbeState(
        root: File,
        rootfsBinExists: Boolean,
        prootBinExists: Boolean,
    ): ProbeState? {
        val brokenMark = File(root, PROBE_BROKEN_MARKER)
        if (brokenMark.isFile) {
            val err = runCatching { brokenMark.readText().trim().ifBlank { null } }.getOrNull()
            return ProbeState(broken = true, error = err)
        }
        val okMark = File(root, PROBE_OK_MARKER)
        if (okMark.isFile) {
            return ProbeState(broken = false, error = null)
        }
        val readyMark = File(root, READY_MARKER)
        if (rootfsBinExists && prootBinExists && readyMark.isFile) {
            return ProbeState(broken = false, error = null)
        }
        return null
    }

    private fun persistProbeMarker(root: File, state: ProbeState) {
        runCatching {
            val okMark = File(root, PROBE_OK_MARKER)
            val brokenMark = File(root, PROBE_BROKEN_MARKER)
            if (state.broken) {
                okMark.delete()
                root.mkdirs()
                brokenMark.writeText(state.error ?: "")
            } else {
                brokenMark.delete()
                root.mkdirs()
                okMark.writeText("ok")
            }
        }
    }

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

    /** 状态透出：冷启动时检查磁盘上的 rootfs 与 probe marker，不再只看内存缓存 */
    fun status(ctx: Context): Pair<Boolean, String?> {
        val root = rootfsDir(ctx)
        val rootfsBinExists = root.resolve("bin").exists()
        val prootBinExists = File(ctx.filesDir, "proot-bin/proot").exists()
        val snapshot = probeState ?: readDiskProbeState(root, rootfsBinExists, prootBinExists)
        return evaluateStatus(
            rootfsBinExists = rootfsBinExists,
            prootBinExists = prootBinExists,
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

    /** 重试：清失败缓存 + readyMark + probe marker，下次 ensure 重新解压 rootfs */
    fun resetAndRetry(ctx: Context) {
        synchronized(initLock) {
            ensureFatal = null
            probeState = null
            initialized = false
            val root = rootfsDir(ctx)
            File(root, READY_MARKER).delete()
            File(root, PROBE_OK_MARKER).delete()
            File(root, PROBE_BROKEN_MARKER).delete()
        }
    }

    private fun prootTmpDir(ctx: Context): File =
        File(ctx.cacheDir, "proot-tmp").apply { mkdirs() }

    /** 判断 ensure() 最终是否应返回可用（若已探测到 ptrace/seccomp 不可用则必须返回 false，以便降级 Termux） */
    internal fun evaluateEnsureResult(rootfsBinExists: Boolean, probe: ProbeState?): Boolean =
        rootfsBinExists && probe?.broken != true

    /** 首次解压 proot 二进制 + rootfs（~80MB 解压后），进度回调 0..100；若 ptrace 被禁用返回 false 以便降级 Termux */
    fun ensure(ctx: Context, onProgress: (Int) -> Unit = {}): Boolean {
        if (initialized && rootfsDir(ctx).resolve("bin").exists()) {
            val probe = probeState ?: readDiskProbeState(
                rootfsDir(ctx),
                rootfsBinExists = true,
                prootBinExists = File(ctx.filesDir, "proot-bin/proot").exists(),
            )
            return evaluateEnsureResult(rootfsBinExists = true, probe = probe)
        }
        return synchronized(initLock) {
            if (initialized && rootfsDir(ctx).resolve("bin").exists()) {
                val probe = probeState ?: readDiskProbeState(
                    rootfsDir(ctx),
                    rootfsBinExists = true,
                    prootBinExists = File(ctx.filesDir, "proot-bin/proot").exists(),
                )
                return@synchronized evaluateEnsureResult(rootfsBinExists = true, probe = probe)
            }
            // 失败缓存（进程级）：初始化/解压失败后不再重试——否则每次调用都重解 80MB rootfs
            ensureFatal?.let { return@synchronized false }
            runCatching {
                ensureProotBinaries(ctx)
                val root = rootfsDir(ctx)
                val readyMark = File(root, READY_MARKER)
                if (!readyMark.exists() || !root.resolve("bin").exists()) {
                    root.mkdirs()
                    onProgress(5)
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
                // resolv.conf（联网：加入国内可达 DNS 223.5.5.5 / 119.29.29.29 及 8.8.8.8 兜底）
                runCatching {
                    File(root, "etc").mkdirs()
                    File(root, "etc/resolv.conf").writeText(buildResolvConf(readSystemDns(ctx)))
                }
                initialized = true
                // 首次完成初始化时顺带执行一次真实 ptrace 探测并落盘 marker
                val prootBin = File(ctx.filesDir, "proot-bin/proot")
                val binExists = root.resolve("bin").exists()
                if (probeState == null && binExists && prootBin.exists()) {
                    runCatching { probeProot(ctx, prootBin.absolutePath, root) }
                }
                onProgress(100)
                evaluateEnsureResult(rootfsBinExists = binExists, probe = probeState)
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
        extraBinds: List<String> = emptyList(),
    ): List<String> = buildList {
        add(prootPath)
        add("-r"); add(rootfsPath)
        add("-b"); add("/dev")
        add("-b"); add("/proc")
        add("-b"); add("/sys")
        add("-b"); add("/sdcard")
        add("-b"); add("/data/local/tmp")
        add("-b"); add("$workspacePath:/root/workspace")
        add("-b"); add("$workspacePath:/home/user/workspace")
        add("-b"); add(cacheDirPath)
        extraBinds.forEach { bind ->
            if (bind.isNotBlank()) {
                add("-b"); add(bind)
            }
        }
        add("-w"); add("/root/workspace")
        add("-0")
        add("/usr/bin/env")
        add("-i")
        add("HOME=/root")
        add("PATH=/usr/local/bin:/usr/local/sbin:/usr/bin:/usr/sbin:/bin:/sbin")
        add("TERM=xterm-256color")
        add("LANG=C.UTF-8")
        add("/bin/bash")
        add("-c")
        add(command)
    }

    private fun runProcessWithTimeout(
        pb: ProcessBuilder,
        timeoutSec: Long,
        maxChars: Int,
        stdin: String? = null,
    ): Pair<Int?, String> {
        val p = pb.start()
        try {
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
        } catch (e: InterruptedException) {
            p.destroyForcibly()
            Thread.currentThread().interrupt()
            throw e
        } finally {
            if (p.isAlive) {
                p.destroyForcibly()
                runCatching { p.waitFor(2, TimeUnit.SECONDS) }
            }
        }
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
            persistProbeMarker(root, nextState)
            if (!ok) cn.adgry.maling.util.DebugLog.w("PRoot", "probe failed → ${ensureFatalOrProbeHint(root)}")
            ok
        }
    }

    private fun ensureFatalOrProbeHint(root: File): String =
        if (!root.resolve("bin").exists()) "rootfs 未就绪（${ensureFatal ?: "bin 缺失"}）" else (probeState?.error ?: "ROM ptrace 限制或 proot 环境问题")

    /** 在 Ubuntu 内执行命令（PRoot 用户空间，支持协程取消与静态工具链绑定） */
    suspend fun exec(ctx: Context, command: String, timeoutSec: Int = 150, stdin: String? = null): String {
        val root = rootfsDir(ctx)
        val proot = File(ctx.filesDir, "proot-bin/proot").absolutePath
        val termuxLib = File(ctx.filesDir, "usr/lib").absolutePath
        val ws = cn.adgry.maling.tools.BuiltinTools.workspaceRoot().absolutePath
        File(root, "root/workspace").mkdirs()
        File(root, "home/user/workspace").mkdirs()
        return try {
            val probed = runInterruptible(Dispatchers.IO) { probeProot(ctx, proot, root) }
            if (!probed) {
                return "ERROR: ${probeState?.error ?: "Ubuntu 沙箱在本机不可用，命令可改用 Termux/本地沙箱执行"}"
            }
            val extraBinds = buildList {
                val staticDir = File(ctx.filesDir, "static")
                if (staticDir.isDirectory) add(staticDir.absolutePath)
            }
            val pb = ProcessBuilder(
                buildProotExecCommand(
                    prootPath = proot,
                    rootfsPath = root.absolutePath,
                    workspacePath = ws,
                    cacheDirPath = ctx.cacheDir.absolutePath,
                    command = command,
                    extraBinds = extraBinds,
                ),
            )
            val prootLibDir = File(ctx.filesDir, "proot-bin").absolutePath
            val loaderPath = prootLoaderFile(ctx).absolutePath
            pb.redirectErrorStream(true).apply {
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
            val (code, out) = runInterruptible(Dispatchers.IO) {
                runProcessWithTimeout(pb, timeoutSec = timeoutSec.toLong(), maxChars = 60_000, stdin = stdin)
            }
            if (code == null) {
                return "ERROR: 命令超时（${timeoutSec}s，已终止）。长任务请让命令自身后台化（nohup … &）后轮询输出文件"
            }
            out.ifBlank { "(exit=$code，无标准输出)" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: " + (e.message ?: "未知")
        }
    }

    /** 解析 PAX 扩展头（'x'）中的 path / linkpath 字段 */
    private fun parsePaxRecords(data: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val text = String(data, Charsets.UTF_8)
        var idx = 0
        while (idx < text.length) {
            val sp = text.indexOf(' ', idx)
            if (sp <= idx) break
            val recLen = text.substring(idx, sp).toIntOrNull() ?: break
            if (recLen <= 0) break
            val nl = text.indexOf('\n', sp + 1)
            val end = if (nl >= 0) nl else text.length
            val kv = text.substring(sp + 1, end)
            val eq = kv.indexOf('=')
            if (eq > 0) {
                result[kv.substring(0, eq)] = kv.substring(eq + 1)
            }
            idx = if (nl >= 0) nl + 1 else text.length
        }
        return result
    }

    /**
     * 纯 Java tar 解压（ustar + GNU 'L'/'K' + PAX 'x' + hardlink '1'）：
     * - 跳过设备文件/fifo（rootfs 里 /dev 条目在非 root 下 mknod 必失败）
     * - symlink 用 Files.createSymbolicLink；hardlink 用 Files.createLink（失败回退拷贝）
     * - 仅对 tar mode 含可执行位的文件设 +x，按 canonicalPath 校验防路径逃逸
     */
    private fun extractTar(input: java.io.InputStream, destRoot: File, onProgress: (Int, Int) -> Unit) {
        val destCanon = destRoot.canonicalPath.trimEnd(File.separatorChar)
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
            if (header.all { it == 0.toByte() }) return
            fun str(a: Int, b: Int) = String(header, a, b - a, Charsets.UTF_8).trimEnd('\u0000', ' ')
            fun oct(a: Int, b: Int): Long {
                val raw = String(header, a, b - a, Charsets.UTF_8).trimEnd('\u0000', ' ')
                return if (raw.isEmpty()) 0L else runCatching { java.lang.Long.parseLong(raw.trim(), 8) }.getOrDefault(0L)
            }
            val type = header[156]
            val mode = oct(100, 108)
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
            val pad = ((512 - (size % 512)) % 512).toInt()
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
                'x'.code.toByte() -> {
                    val pax = parsePaxRecords(data)
                    pax["path"]?.let { pendingLongName = it }
                    pax["linkpath"]?.let { pendingLongLink = it }
                    continue
                }
                'g'.code.toByte() -> continue
            }
            val realName = (pendingLongName ?: name).replace('\\', '/').trimStart('/')
            val linkTarget = pendingLongLink ?: str(157, 257)
            pendingLongName = null; pendingLongLink = null
            if (realName.isEmpty() || realName == "." || realName.split('/').any { it == ".." }) continue
            val out = File(destRoot, realName.removePrefix("./"))
            val outCanon = runCatching { out.canonicalPath }.getOrNull() ?: continue
            if (outCanon != destCanon && !outCanon.startsWith(destCanon + File.separator)) continue
            when (type) {
                '5'.code.toByte() -> out.mkdirs()
                '2'.code.toByte() -> runCatching {
                    out.parentFile?.mkdirs()
                    Files.deleteIfExists(out.toPath())
                    Files.createSymbolicLink(out.toPath(), Paths.get(linkTarget))
                }
                '1'.code.toByte() -> runCatching {
                    val cleanTarget = linkTarget.replace('\\', '/').trimStart('/').removePrefix("./")
                    if (cleanTarget.split('/').any { it == ".." }) return@runCatching
                    val targetFile = File(destRoot, cleanTarget)
                    val targetCanon = targetFile.canonicalPath
                    if (!targetCanon.startsWith(destCanon + File.separator)) return@runCatching
                    out.parentFile?.mkdirs()
                    Files.deleteIfExists(out.toPath())
                    if (targetFile.exists()) {
                        runCatching { Files.createLink(out.toPath(), targetFile.toPath()) }
                            .onFailure { targetFile.copyTo(out, overwrite = true) }
                    }
                }
                '0'.code.toByte(), 0.toByte() -> {
                    out.parentFile?.mkdirs()
                    out.writeBytes(data)
                    val execBit = (mode and 0b001_001_001L) != 0L
                    val inBinDir = realName.startsWith("bin/") || realName.startsWith("sbin/") ||
                        realName.startsWith("usr/bin/") || realName.startsWith("usr/sbin/") ||
                        realName.contains("/libexec/")
                    if (execBit || (mode == 0L && inBinDir)) {
                        runCatching { out.setExecutable(true, false) }
                    }
                }
                else -> { /* '3' char/'4' block/'6' fifo：跳过 */ }
            }
            entries++
            if (entries and 0x3F == 0) onProgress(entries, entries + 64)
        }
    }
}
