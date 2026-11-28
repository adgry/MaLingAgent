package cn.adgry.maling.data

import android.content.Context
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 插件持久化：filesDir/plugins/<id>.json（加锁 + 原子落盘 + 有界读取 + 工具名/端点校验） */
class PluginRepo private constructor(
    private val dirProvider: () -> File,
) {
    constructor(context: Context) : this({ File(context.filesDir, "plugins").apply { mkdirs() } })

    internal constructor(pluginsDir: File) : this({ pluginsDir.apply { mkdirs() } })

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val dir: File get() = dirProvider()
    private val ioLock = ReentrantLock()

    private fun safeFileForId(id: String): File {
        require(validIdRegex.matches(id) && !id.contains("..") && !id.startsWith(".")) {
            "插件 id 格式非法（仅允许字母、数字、点、下划线、连字符）"
        }
        val base = dir.canonicalFile
        val target = File(base, "$id.json")
        require(target.canonicalPath.startsWith(base.path + File.separator)) { "非法插件文件路径" }
        return target
    }

    fun list(): List<PluginManifest> = ioLock.withLock {
        dir.listFiles { f -> f.isFile && f.extension == "json" && !f.name.startsWith(".") }
            ?.mapNotNull { file ->
                val raw = readBoundedUtf8(file, MAX_MANIFEST_BYTES) ?: return@mapNotNull null
                runCatching { json.decodeFromString<PluginManifest>(raw) }.getOrNull()
            }
            ?: emptyList()
    }

    fun save(m: PluginManifest) {
        val target = safeFileForId(m.id)
        val payload = json.encodeToString(PluginManifest.serializer(), m)
        ioLock.withLock {
            atomicWrite(target, payload)
        }
    }

    fun delete(id: String) {
        ioLock.withLock {
            runCatching { safeFileForId(id).delete() }
        }
    }

    fun installFromText(text: String): Result<PluginManifest> = runCatching {
        val m = parseAndValidate(text, json)
        save(m)
        m
    }

    private fun atomicWrite(target: File, payload: String) {
        val parent = target.parentFile?.apply { mkdirs() } ?: dir
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val bytes = payload.toByteArray(Charsets.UTF_8)
        try {
            tmp.outputStream().use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) {
                    val bak = File(parent, ".${target.name}.bak")
                    bak.delete()
                    if (target.renameTo(bak)) {
                        if (tmp.renameTo(target)) {
                            bak.delete()
                        } else {
                            bak.renameTo(target)
                            target.writeBytes(bytes)
                        }
                    } else {
                        target.writeBytes(bytes)
                    }
                } else {
                    target.writeBytes(bytes)
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        internal const val MAX_MANIFEST_BYTES: Long = 512L * 1024L

        private val validIdRegex = Regex("^[A-Za-z0-9._-]+$")
        private val validToolNameRegex = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val placeholderRegex = Regex("\\{\\{\\s*[A-Za-z0-9_.-]+\\s*\\}\\}")
        private val allowedMethods = setOf("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD")
        private val defaultJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val builtinToolsLower: Set<String> by lazy {
            AppSettings.defaultTools().mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        }

        internal fun isValidEndpointUrlTemplate(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
                return false
            }
            val lower = trimmed.lowercase(Locale.ROOT)
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                return false
            }
            val substituted = placeholderRegex.replace(trimmed, "placeholder").replace("|", "%7C")
            val parsed = substituted.toHttpUrlOrNull() ?: return false
            return (parsed.scheme == "http" || parsed.scheme == "https") && parsed.host.isNotBlank()
        }

        internal fun readBoundedUtf8(file: File, maxBytes: Long = MAX_MANIFEST_BYTES): String? {
            if (!file.isFile || file.length() > maxBytes) return null
            val out = ByteArrayOutputStream(minOf(file.length().coerceAtLeast(256L), 32_768L).toInt())
            val buf = ByteArray(16 * 1024)
            var total = 0L
            file.inputStream().buffered().use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
            }
            return out.toString("UTF-8")
        }

        internal fun parseAndValidate(text: String, json: Json = defaultJson): PluginManifest {
            val trimmed = text.trim()
            require(trimmed.toByteArray(Charsets.UTF_8).size.toLong() <= MAX_MANIFEST_BYTES) {
                "插件清单体积超过上限（最大 512 KB）"
            }
            val m = json.decodeFromString(PluginManifest.serializer(), trimmed)
            require(m.id.isNotBlank() && m.name.isNotBlank()) { "插件缺少 id 或 name" }
            require(validIdRegex.matches(m.id) && !m.id.contains("..") && !m.id.startsWith(".")) {
                "插件 id 格式非法（仅允许字母、数字、点、下划线、连字符）"
            }
            require(m.tools.isNotEmpty()) { "插件至少要声明一个工具" }
            val seenToolNames = HashSet<String>(m.tools.size)
            for (tool in m.tools) {
                val toolName = tool.name.trim()
                require(toolName.isNotEmpty() && tool.endpoint.url.isNotBlank()) { "工具缺少 name 或 url" }
                require(validToolNameRegex.matches(toolName)) {
                    "工具名「$toolName」格式非法（仅允许 1-64 位字母、数字、下划线或连字符）"
                }
                val lowerName = toolName.lowercase(Locale.ROOT)
                require(seenToolNames.add(lowerName)) { "插件内存在重复工具名：$toolName" }
                require(lowerName !in builtinToolsLower) { "插件工具名与内置工具冲突：$toolName" }
                val method = tool.endpoint.method.trim().uppercase(Locale.ROOT)
                require(method in allowedMethods) {
                    "工具「$toolName」的 HTTP 方法非法：${tool.endpoint.method}（仅支持 GET/POST/PUT/DELETE/PATCH/HEAD）"
                }
                require(isValidEndpointUrlTemplate(tool.endpoint.url)) {
                    "工具「$toolName」的 endpoint.url 必须为合法 http:// 或 https:// 地址模板"
                }
            }
            return m
        }
    }
}
