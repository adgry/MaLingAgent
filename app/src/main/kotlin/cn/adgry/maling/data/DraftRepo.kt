package cn.adgry.maling.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 单会话未发送草稿（正文 + 附件工作区相对路径） */
@Serializable
data class SessionDraft(
    val text: String = "",
    val attachedRelPaths: List<String> = emptyList(),
    val updatedAt: Long = 0L,
)

/**
 * W4-7 持久化会话草稿仓库：filesDir/drafts/<sessionId>.json
 * - 严格校验 sessionId 并校验规范路径在目录内，阻断路径穿越；
 * - 原子写盘（tmp + fsync + rename），空草稿自动清理文件；
 * - 线程安全（ReentrantLock），供 ChatScreen 防抖自动保存与抽屉 [草稿] 标记使用。
 */
class DraftRepo(private val dir: File) {

    constructor(context: Context) : this(File(context.filesDir, DRAFTS_DIR_NAME))

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun safeDraftFile(sessionId: String): File? {
        val clean = sessionId.trim()
        if (!isValidSessionId(clean)) return null
        val baseCanon = runCatching { dir.apply { mkdirs() }.canonicalFile }.getOrNull() ?: return null
        val target = runCatching { File(baseCanon, "$clean.json").canonicalFile }.getOrNull() ?: return null
        val prefix = if (baseCanon.path.endsWith(File.separator)) baseCanon.path else baseCanon.path + File.separator
        if (!target.path.startsWith(prefix)) return null
        return target
    }

    /** 读取会话草稿；不存在、损坏或为空时返回 null */
    fun load(sessionId: String): SessionDraft? = lock.withLock {
        val file = safeDraftFile(sessionId) ?: return null
        if (!file.isFile) return null
        val draft = runCatching {
            json.decodeFromString(SessionDraft.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null
        if (draft.text.isBlank() && draft.attachedRelPaths.isEmpty()) return null
        draft
    }

    /** 保存会话草稿；若正文与附件均为空则自动删除草稿文件 */
    fun save(sessionId: String, text: String, attachedRelPaths: List<String> = emptyList()) {
        lock.withLock {
            val file = safeDraftFile(sessionId) ?: return@withLock
            val cleanPaths = attachedRelPaths.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (text.isBlank() && cleanPaths.isEmpty()) {
                runCatching { if (file.exists()) file.delete() }
                return@withLock
            }
            val draft = SessionDraft(
                text = text,
                attachedRelPaths = cleanPaths,
                updatedAt = System.currentTimeMillis(),
            )
            val payload = json.encodeToString(SessionDraft.serializer(), draft)
            atomicWrite(file, payload)
        }
    }

    /** 清除指定会话草稿 */
    fun clear(sessionId: String) {
        lock.withLock {
            val file = safeDraftFile(sessionId) ?: return@withLock
            runCatching { if (file.exists()) file.delete() }
        }
    }

    /** 返回当前存在非空草稿的会话 ID 集合（供会话抽屉展示 [草稿] 标记） */
    fun draftSessionIds(): Set<String> = lock.withLock {
        if (!dir.isDirectory) return emptySet()
        val files = dir.listFiles { f ->
            f.isFile && f.extension.equals("json", ignoreCase = true) && !f.name.startsWith(".")
        } ?: return emptySet()
        val ids = LinkedHashSet<String>()
        for (file in files) {
            val id = file.nameWithoutExtension
            if (!isValidSessionId(id)) continue
            val draft = runCatching {
                json.decodeFromString(SessionDraft.serializer(), file.readText(Charsets.UTF_8))
            }.getOrNull() ?: continue
            if (draft.text.isNotBlank() || draft.attachedRelPaths.isNotEmpty()) {
                ids.add(id)
            }
        }
        ids
    }

    fun clearAll() {
        lock.withLock {
            if (!dir.isDirectory) return@withLock
            dir.listFiles()?.forEach { f ->
                if (f.isFile && (f.extension == "json" || f.extension == "tmp" || f.extension == "bak")) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun atomicWrite(target: File, payload: String) {
        val parent = target.parentFile?.apply { mkdirs() } ?: dir.apply { mkdirs() }
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payload.toByteArray(Charsets.UTF_8))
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
                            target.writeText(payload, Charsets.UTF_8)
                        }
                    } else {
                        target.writeText(payload, Charsets.UTF_8)
                    }
                } else {
                    target.writeText(payload, Charsets.UTF_8)
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    companion object {
        const val DRAFTS_DIR_NAME = "drafts"
        private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,128}$")

        fun isValidSessionId(id: String): Boolean = VALID_ID_REGEX.matches(id)
    }
}
