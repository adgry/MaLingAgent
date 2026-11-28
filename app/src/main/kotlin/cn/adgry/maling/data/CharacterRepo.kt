package cn.adgry.maling.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.util.UUID

/** 角色卡（Operit/SillyTavern V2 兼容） */
@Serializable
data class CharacterCard(
    val name: String = "",
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val firstMes: String = "",
    val mesExample: String = "",
    val creatorNotes: String = "",
    val systemPrompt: String = "",
    val postHistoryInstructions: String = "",
    val alternateGreetings: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val creator: String = "",
    val characterVersion: String = "v2",
    val avatar: String = "",
    val characterBook: CharacterBook? = null,   // 世界书（lorebook）
)

/** 世界书（SillyTavern V2 character_book） */
@Serializable
data class CharacterBook(
    val name: String = "",
    val entries: List<LoreEntry> = emptyList(),
)

@Serializable
data class LoreEntry(
    val keys: List<String> = emptyList(),   // 触发关键词
    val content: String = "",               // 注入内容
    val enabled: Boolean = true,
    val insertionOrder: Int = 0,
)

object CharacterRepo {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    @Volatile
    private var dir: File? = null

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "characters").apply { mkdirs() }
    }

    internal fun initForTest(charactersDir: File) {
        dir = charactersDir.apply { mkdirs() }
    }

    private fun safeStem(name: String, fallback: String = "未命名"): String {
        val cleaned = name.trim()
            .replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1F\\x7F]"), "_")
            .replace("..", "_")
            .trim('.')
        return cleaned.ifBlank { fallback }
    }

    private fun safeCardFile(baseDir: File, name: String): File {
        val baseCanon = baseDir.canonicalFile
        val target = File(baseCanon, "${safeStem(name)}.json").canonicalFile
        require(target.path.startsWith(baseCanon.path + File.separator)) { "非法角色卡路径" }
        return target
    }

    fun list(): List<CharacterCard> {
        val d = dir ?: return emptyList()
        return d.listFiles { f -> f.isFile && f.extension == "json" }
            ?.mapNotNull { runCatching { json.decodeFromString<CharacterCard>(it.readText(Charsets.UTF_8)) }.getOrNull() }
            ?: emptyList()
    }

    fun save(c: CharacterCard): Boolean = runCatching {
        val d = dir ?: return false
        d.mkdirs()
        val target = safeCardFile(d, c.name)
        val payload = json.encodeToString(CharacterCard.serializer(), c)
        val tmp = File(d, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        true
    }.getOrDefault(false)

    fun importAvatar(name: String, src: File): String? = runCatching {
        val d = dir ?: return null
        d.mkdirs()
        val ext = src.extension.trim().lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "png" }
        val baseCanon = d.canonicalFile
        val dest = File(baseCanon, "avatar_${safeStem(name)}.$ext").canonicalFile
        if (!dest.path.startsWith(baseCanon.path + File.separator)) return null
        src.copyTo(dest, overwrite = true)
        dest.name
    }.getOrNull()

    fun avatarFile(c: CharacterCard): File? {
        val d = dir ?: return null
        val raw = c.avatar.trim()
        if (raw.isEmpty() || raw.contains('/') || raw.contains('\\') || raw.contains("..") || raw.contains('\u0000')) {
            return null
        }
        val baseCanon = d.canonicalFile
        val target = runCatching { File(baseCanon, raw).canonicalFile }.getOrNull() ?: return null
        if (!target.path.startsWith(baseCanon.path + File.separator)) return null
        return target.takeIf(File::isFile)
    }

    fun delete(name: String): Boolean = runCatching {
        val d = dir ?: return false
        safeCardFile(d, name).delete()
    }.getOrDefault(false)

    private fun safeStr(el: JsonElement?): String? = when (el) {
        null, is JsonNull -> null
        is JsonPrimitive -> el.contentOrNull
        else -> null
    }

    private fun safeBool(el: JsonElement?): Boolean? = when (el) {
        null, is JsonNull -> null
        is JsonPrimitive -> el.booleanOrNull
        else -> null
    }

    private fun safeInt(el: JsonElement?): Int? = when (el) {
        null, is JsonNull -> null
        is JsonPrimitive -> el.intOrNull
        else -> null
    }

    private fun str(obj: JsonObject?, key: String): String = safeStr(obj?.get(key)) ?: ""

    private fun strList(obj: JsonObject?, key: String): List<String> =
        (obj?.get(key) as? JsonArray)?.mapNotNull { safeStr(it) } ?: emptyList()

    private fun parseBook(el: JsonElement?): CharacterBook? = runCatching {
        val obj = el as? JsonObject ?: return null
        val entries = (obj["entries"] as? JsonArray)
            ?.mapNotNull { e ->
                val eo = e as? JsonObject ?: return@mapNotNull null
                val keys = (eo["keys"] as? JsonArray)
                    ?.mapNotNull { safeStr(it)?.takeIf(String::isNotBlank) }
                    ?: emptyList()
                val content = safeStr(eo["content"]) ?: ""
                val enabled = safeBool(eo["enabled"]) ?: true
                val order = safeInt(eo["insertion_order"]) ?: safeInt(eo["insertionOrder"]) ?: 0
                LoreEntry(
                    keys = keys,
                    content = content,
                    enabled = enabled,
                    insertionOrder = order,
                )
            } ?: emptyList()
        CharacterBook(name = safeStr(obj["name"]) ?: "", entries = entries)
    }.getOrNull()

    fun importFromJson(text: String): CharacterCard? = runCatching {
        val root = json.parseToJsonElement(text) as? JsonObject ?: return null
        val data = root["data"] as? JsonObject
        val src = data ?: root
        CharacterCard(
            name = str(src, "name"),
            description = str(src, "description"),
            personality = str(src, "personality"),
            scenario = str(src, "scenario"),
            firstMes = str(src, "first_mes").ifEmpty { str(src, "firstMes") },
            mesExample = str(src, "mes_example").ifEmpty { str(src, "mesExample") },
            creatorNotes = str(src, "creator_notes").ifEmpty { str(src, "creatorNotes") },
            systemPrompt = str(src, "system_prompt").ifEmpty { str(src, "systemPrompt") },
            postHistoryInstructions = str(src, "post_history_instructions").ifEmpty { str(src, "postHistoryInstructions") },
            alternateGreetings = strList(src, "alternate_greetings").ifEmpty { strList(src, "alternateGreetings") },
            tags = strList(src, "tags"),
            creator = str(src, "creator"),
            characterBook = parseBook(src["character_book"] ?: src["characterBook"]),
        )
    }.getOrNull()
}
