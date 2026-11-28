package cn.adgry.maling.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** SSH 连接（执行 + 本地端口转发隧道）；JSch 维护版 */
object SshClient {

    private const val MAX_STDOUT_BYTES = 128 * 1024
    private const val MAX_STDERR_BYTES = 32 * 1024
    private const val FORWARD_TTL_MS = 15L * 60L * 1000L

    @Volatile
    var config: SshConfig? = null

    private val forwardScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeForwards = ConcurrentHashMap<Int, Pair<com.jcraft.jsch.Session, Job>>()

    data class SshConfig(
        val host: String,
        val port: Int = 22,
        val user: String,
        val password: String = "",
        val keyPath: String = "",     // 私钥文件路径（优先于密码）
        val passphrase: String = "",
    )

    /** 限容输出流：超过上限后继续消费写入避免 SSH 通道背压死锁，同时防止大输出 OOM */
    internal class BoundedOutputStream(private val maxBytes: Int) : OutputStream() {
        private val buf = ByteArrayOutputStream()
        var truncated: Boolean = false
            private set

        override fun write(b: Int) {
            if (buf.size() < maxBytes) buf.write(b) else truncated = true
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val remain = maxBytes - buf.size()
            if (remain > 0) {
                val take = minOf(remain, len)
                buf.write(b, off, take)
                if (take < len) truncated = true
            } else {
                truncated = true
            }
        }

        fun text(): String = buf.toString(Charsets.UTF_8.name())
    }

    /** 持久化 TOFU 主机指纹文件路径（filesDir/ssh_known_hosts） */
    internal fun knownHostsFile(
        filesDir: File? = runCatching { cn.adgry.maling.tools.BuiltinTools.appContext().filesDir }.getOrNull(),
    ): File? = filesDir?.let { File(it, "ssh_known_hosts") }

    private fun newSession(cfg: SshConfig): com.jcraft.jsch.Session =
        com.jcraft.jsch.JSch().run {
            knownHostsFile()?.let { kh ->
                runCatching {
                    kh.parentFile?.mkdirs()
                    if (!kh.exists()) kh.createNewFile()
                    setKnownHosts(kh.absolutePath)
                }
            }
            val session = getSession(cfg.user, cfg.host, cfg.port)
            if (cfg.keyPath.isNotBlank()) {
                addIdentity(cfg.keyPath, cfg.passphrase)
            } else {
                session.setPassword(cfg.password)
            }
            session.setConfig("StrictHostKeyChecking", "accept-new")
            session.setConfig("PreferredAuthentications", "publickey,password")
            session.serverAliveInterval = 30_000
            session.serverAliveCountMax = 3
            session.connect(8000)
            session
        }

    internal fun formatExecOutput(stdout: String, stderr: String, exitStatus: Int, truncated: Boolean): String {
        val outPart = stdout.trimEnd()
        val errPart = stderr.trimEnd()
        val combined = when {
            outPart.isNotEmpty() && errPart.isNotEmpty() -> "$outPart\n[stderr]\n$errPart"
            outPart.isNotEmpty() -> outPart
            errPart.isNotEmpty() -> "[stderr]\n$errPart"
            else -> "(exit $exitStatus)"
        }.take(30000)
        return if (truncated) "$combined\n…（输出已截断）" else combined
    }

    /** SSH 执行远程命令（捕获 stderr、持久化 TOFU 主机密钥、响应协程取消） */
    suspend fun exec(
        command: String,
        timeoutSec: Long = 20,
        configOverride: SshConfig? = null,
    ): String = withContext(Dispatchers.IO) {
        val cfg = configOverride ?: config ?: return@withContext "ERROR: SSH 未配置（设置→工具与权限→SSH 隧道）"
        val safeTimeoutSec = timeoutSec.coerceIn(1L, 600L)
        var session: com.jcraft.jsch.Session? = null
        var channel: com.jcraft.jsch.ChannelExec? = null
        try {
            val s = runInterruptible(Dispatchers.IO) { newSession(cfg) }
            session = s
            val ch = s.openChannel("exec") as com.jcraft.jsch.ChannelExec
            channel = ch
            ch.setCommand(command)
            val out = BoundedOutputStream(MAX_STDOUT_BYTES)
            val err = BoundedOutputStream(MAX_STDERR_BYTES)
            ch.outputStream = out
            ch.setErrStream(err)
            runInterruptible(Dispatchers.IO) { ch.connect((safeTimeoutSec * 1000).toInt()) }
            val deadline = System.currentTimeMillis() + safeTimeoutSec * 1000L
            while (!ch.isClosed && System.currentTimeMillis() < deadline) {
                delay(50)
            }
            val timedOut = !ch.isClosed
            runCatching { ch.disconnect() }
            if (timedOut) {
                val partial = formatExecOutput(out.text(), err.text(), ch.exitStatus, out.truncated || err.truncated)
                "ERROR(ssh): 命令超时（${safeTimeoutSec}s）\n$partial"
            } else {
                formatExecOutput(out.text(), err.text(), ch.exitStatus, out.truncated || err.truncated)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR(ssh): ${e.message}"
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
        }
    }

    /** 关闭指定本地端口转发隧道 */
    fun closeForward(localPort: Int): Boolean {
        val entry = activeForwards.remove(localPort) ?: return false
        entry.second.cancel()
        runCatching { entry.first.disconnect() }
        return true
    }

    /** 关闭全部活跃的 SSH 端口转发隧道 */
    fun closeAllForwards() {
        val ports = activeForwards.keys.toList()
        ports.forEach { closeForward(it) }
    }

    /** SSH 本地端口转发隧道（如把远程内网 LLM API 转发到本地） */
    suspend fun forward(localPort: Int, remoteHost: String, remotePort: Int): String = withContext(Dispatchers.IO) {
        val cfg = config ?: return@withContext "ERROR: SSH 未配置"
        var session: com.jcraft.jsch.Session? = null
        try {
            // 指定固定本地端口时先关闭已有同端口隧道，避免重绑触发 BindException
            if (localPort > 0) {
                closeForward(localPort)
            }
            val s = runInterruptible(Dispatchers.IO) { newSession(cfg) }
            session = s
            val assigned = runInterruptible(Dispatchers.IO) {
                s.setPortForwardingL(localPort, remoteHost, remotePort)
            }
            lateinit var entry: Pair<com.jcraft.jsch.Session, Job>
            val ttlJob = forwardScope.launch(start = CoroutineStart.LAZY) {
                try {
                    delay(FORWARD_TTL_MS)
                } finally {
                    activeForwards.remove(assigned, entry)
                    runCatching { s.disconnect() }
                }
            }
            entry = s to ttlJob
            val prev = activeForwards.put(assigned, entry)
            if (prev != null && prev !== entry) {
                prev.second.cancel()
                runCatching { prev.first.disconnect() }
            }
            ttlJob.start()
            "OK: 隧道 127.0.0.1:$assigned → ${cfg.host} → $remoteHost:$remotePort（15 分钟内有效）"
        } catch (e: CancellationException) {
            runCatching { session?.disconnect() }
            throw e
        } catch (e: Exception) {
            runCatching { session?.disconnect() }
            "ERROR(ssh-forward): ${e.message}"
        }
    }
}
