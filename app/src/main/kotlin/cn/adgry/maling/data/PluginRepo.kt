package cn.adgry.maling.data

import android.content.Context
import kotlinx.serialization.json.Json
import java.io.File

/** 插件持久化：filesDir/plugins/<id>.json */
class PluginRepo(private val context: Context) {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val dir: File get() = File(context.filesDir, "plugins").apply { mkdirs() }

    private fun safeFileForId(id: String): File {
        require(validIdRegex.matches(id) && !id.contains("..") && !id.startsWith(".")) {
            "插件 id 格式非法（仅允许字母、数字、点、下划线、连字符）"
        }
        val base = dir.canonicalFile
        val target = File(dir, "$id.json")
        require(target.canonicalPath.startsWith(base.path + File.separator)) { "非法插件文件路径" }
        return target
    }

    fun list(): List<PluginManifest> =
        dir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { json.decodeFromString<PluginManifest>(it.readText()) }.getOrNull() }
            ?: emptyList()

    fun save(m: PluginManifest) { safeFileForId(m.id).writeText(json.encodeToString(PluginManifest.serializer(), m)) }
    fun delete(id: String) { runCatching { safeFileForId(id).delete() } }

    fun installFromText(text: String): Result<PluginManifest> = runCatching {
        val m = parseAndValidate(text, json)
        save(m)
        m
    }

    companion object {
        private val validIdRegex = Regex("^[A-Za-z0-9._-]+$")
        private val defaultJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        internal fun parseAndValidate(text: String, json: Json = defaultJson): PluginManifest {
            val m = json.decodeFromString(PluginManifest.serializer(), text.trim())
            require(m.id.isNotBlank() && m.name.isNotBlank()) { "插件缺少 id 或 name" }
            require(validIdRegex.matches(m.id) && !m.id.contains("..") && !m.id.startsWith(".")) {
                "插件 id 格式非法（仅允许字母、数字、点、下划线、连字符）"
            }
            require(m.tools.isNotEmpty()) { "插件至少要声明一个工具" }
            require(m.tools.all { it.name.isNotBlank() && it.endpoint.url.isNotBlank() }) { "工具缺少 name 或 url" }
            require(m.tools.none { it.name.contains(" ") }) { "工具名不能含空格" }
            return m
        }
    }
}
