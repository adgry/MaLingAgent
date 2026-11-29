package cn.adgry.maling.data

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 单条长期记忆（对应 filesDir/memory/<key>.md） */
data class MemoryEntry(
    val key: String,
    val content: String,
    val sizeBytes: Long,
    val updatedAt: Long,
)

/**
 * 长期记忆仓库：与 BuiltinTools(memory_save / memory_read) 和 AgentEngine(loadMemoryContext)
 * 共用同一目录 `filesDir/memory/<key>.md`，支持安全键名校验、原子落盘、检索与 Markdown 导出。
 */
class MemoryRepo(private val dir: File) {

    constructor(context: Context) : this(File(context.filesDir, "memory"))

    // Wave 33 (#494 P2 #10)：按规范目录路径共享跨实例锁，确保多个 MemoryRepo 实例并发原子写入互不踩踏
    private val lock: ReentrantLock = lockForDir(dir)

    val rootDir: File get() = dir

    /** 列出全部有效记忆条目，按最近更新倒序、键名升序排列（与 AgentEngine 自动注入顺序一致） */
    fun list(): List<MemoryEntry> = lock.withLock {
        if (!dir.isDirectory) return emptyList()
        dir.listFiles { f ->
            f.isFile && f.extension.equals("md", ignoreCase = true) && !f.name.startsWith(".")
        }?.mapNotNull { file ->
            val key = file.nameWithoutExtension
            if (validateKey(key).isFailure) return@mapNotNull null
            runCatching {
                val content = readBoundedUtf8(file)
                MemoryEntry(
                    key = key,
                    content = content,
                    sizeBytes = file.length(),
                    updatedAt = file.lastModified(),
                )
            }.getOrNull()
        }?.sortedWith(compareByDescending<MemoryEntry> { it.updatedAt }.thenBy { it.key })
            ?: emptyList()
    }

    /** 读取指定键名的记忆条目；键名非法或不存在时安全返回 null */
    fun read(key: String): MemoryEntry? = lock.withLock {
        val file = resolveFile(key).getOrNull() ?: return null
        if (!file.isFile) return null
        runCatching {
            MemoryEntry(
                key = file.nameWithoutExtension,
                content = readBoundedUtf8(file),
                sizeBytes = file.length(),
                updatedAt = file.lastModified(),
            )
        }.getOrNull()
    }

    /** 保存或更新记忆条目（原子写盘） */
    fun save(key: String, content: String): Result<MemoryEntry> = lock.withLock {
        runCatching {
            val safeKey = validateKey(key).getOrThrow()
            dir.mkdirs()
            val target = resolveFile(safeKey).getOrThrow()
            atomicWrite(target, content)
            MemoryEntry(
                key = safeKey,
                content = content,
                sizeBytes = target.length(),
                updatedAt = target.lastModified(),
            )
        }
    }

    /** 重命名记忆条目（目标键已存在时拒绝覆盖以防误删） */
    fun rename(oldKey: String, newKey: String): Result<MemoryEntry> = lock.withLock {
        runCatching {
            val safeOld = validateKey(oldKey).getOrThrow()
            val safeNew = validateKey(newKey).getOrThrow()
            val oldFile = resolveFile(safeOld).getOrThrow()
            if (!oldFile.isFile) {
                throw IllegalArgumentException("原记忆不存在：$safeOld")
            }
            if (safeOld == safeNew) {
                return@runCatching MemoryEntry(
                    key = safeOld,
                    content = readBoundedUtf8(oldFile),
                    sizeBytes = oldFile.length(),
                    updatedAt = oldFile.lastModified(),
                )
            }
            val newFile = resolveFile(safeNew).getOrThrow()
            val sameCanonical = runCatching { oldFile.canonicalFile == newFile.canonicalFile }.getOrDefault(false)
            if (!sameCanonical && newFile.exists()) {
                throw IllegalArgumentException("目标记忆键已存在：$safeNew")
            }
            if (sameCanonical) {
                // 大小写敏感转换（兼容 macOS/部分不区分大小写文件系统）：纯文件系统重命名，绝不读取内容
                val tmp = File(dir, ".rename_${UUID.randomUUID().toString().take(8)}.tmp")
                try {
                    if (!oldFile.renameTo(tmp)) {
                        throw IllegalStateException("重命名失败：$safeOld")
                    }
                    if (!tmp.renameTo(newFile)) {
                        copyFileLossless(tmp, newFile)
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            } else {
                // 无损迁移：优先直接 renameTo（零拷贝、字节级保持原样），失败时流式复制到 .tmp 再原子重命名并删除源文件
                if (!oldFile.renameTo(newFile)) {
                    copyFileLossless(oldFile, newFile)
                    oldFile.delete()
                }
            }
            val content = readBoundedUtf8(newFile)
            MemoryEntry(
                key = safeNew,
                content = content,
                sizeBytes = newFile.length(),
                updatedAt = newFile.lastModified(),
            )
        }
    }

    /** 删除指定键名的记忆条目 */
    fun delete(key: String): Boolean = lock.withLock {
        val file = resolveFile(key).getOrNull() ?: return false
        if (!file.isFile) return false
        runCatching { file.delete() }.getOrDefault(false)
    }

    /** 按键名或正文模糊搜索记忆条目（大小写不敏感） */
    fun search(query: String): List<MemoryEntry> {
        val q = query.trim()
        val all = list()
        if (q.isEmpty()) return all
        return all.filter { entry ->
            entry.key.contains(q, ignoreCase = true) || entry.content.contains(q, ignoreCase = true)
        }
    }

    /** 统计当前全部有效记忆文件总字节数 */
    fun totalBytes(): Long = lock.withLock {
        if (!dir.isDirectory) return 0L
        dir.listFiles { f ->
            f.isFile && f.extension.equals("md", ignoreCase = true) && !f.name.startsWith(".")
        }?.sumOf { file ->
            if (validateKey(file.nameWithoutExtension).isSuccess) file.length() else 0L
        } ?: 0L
    }

    /** 导出全部记忆为单份可读 Markdown 文档 */
    fun exportMarkdown(nowMs: Long = System.currentTimeMillis()): String {
        val entries = list()
        val total = entries.sumOf { it.sizeBytes }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return buildString {
            append("# 码灵助手 · 长期记忆库导出\n\n")
            append("> 导出时间：").append(fmt.format(Date(nowMs)))
            append(" · 共 ").append(entries.size).append(" 条 · 总计 ").append(total).append(" B\n\n")
            if (entries.isEmpty()) {
                append("（当前暂无长期记忆条目）\n")
            } else {
                entries.forEachIndexed { idx, entry ->
                    append("## ").append(entry.key).append("\n\n")
                    append("> 更新于 ").append(fmt.format(Date(entry.updatedAt)))
                    append(" · ").append(entry.sizeBytes).append(" B\n\n")
                    append(entry.content.trimEnd()).append("\n")
                    if (idx < entries.lastIndex) {
                        append("\n---\n\n")
                    }
                }
            }
        }
    }

    internal fun resolveFile(rawKey: String?): Result<File> {
        val safeKey = validateKey(rawKey).getOrElse { return Result.failure(it) }
        val baseCanon = runCatching { dir.canonicalFile }.getOrDefault(dir.absoluteFile)
        val target = File(baseCanon, "$safeKey.md")
        val targetCanon = runCatching { target.canonicalFile }.getOrDefault(target.absoluteFile)
        val basePath = baseCanon.path.trimEnd(File.separatorChar)
        val inside = targetCanon.path.startsWith(basePath + File.separator) && targetCanon != baseCanon
        if (!inside) {
            return Result.failure(IllegalArgumentException("记忆文件路径越界"))
        }
        return Result.success(targetCanon)
    }

    /** 流式字节级无损复制：先写同目录 .tmp（fsync），再原子重命名到目标，不经过任何字符串解码/截断 */
    private fun copyFileLossless(src: File, dst: File) {
        val parent = dst.parentFile?.apply { mkdirs() } ?: dir
        val tmp = File(parent, ".${dst.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            src.inputStream().buffered().use { ins ->
                tmp.outputStream().use { fos ->
                    ins.copyTo(fos)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun atomicWrite(target: File, content: String) {
        val parent = target.parentFile?.apply { mkdirs() } ?: dir
        val payloadBytes = content.toByteArray(Charsets.UTF_8)
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payloadBytes)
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
                            target.writeBytes(payloadBytes)
                        }
                    } else {
                        target.writeBytes(payloadBytes)
                    }
                } else {
                    target.writeBytes(payloadBytes)
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        const val MAX_KEY_LEN = 128
        const val INJECT_BUDGET_BYTES = 4096
        const val MAX_NOTE_BYTES = 256L * 1024L

        private val MEMORY_KEY_REGEX = Regex("^[a-zA-Z0-9._\\u4e00-\\u9fff-]+$")
        private val dirLocks = ConcurrentHashMap<String, ReentrantLock>()

        private fun lockForDir(dir: File): ReentrantLock {
            val canonicalKey = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return dirLocks.computeIfAbsent(canonicalKey) { ReentrantLock() }
        }

        /** 有界流式读取单条记忆（默认上限 256 KB），防止手工写入超大文件导致列表/读取 OOM */
        internal fun readBoundedUtf8(file: File, maxBytes: Long = MAX_NOTE_BYTES): String {
            val cap = maxBytes.coerceAtLeast(256L)
            val out = ByteArrayOutputStream(minOf(file.length().coerceAtLeast(256L), 16_384L).toInt())
            val buf = ByteArray(16 * 1024)
            var total = 0L
            var truncated = false
            file.inputStream().buffered().use { ins ->
                while (true) {
                    val remain = cap - total
                    if (remain <= 0L) {
                        if (ins.read() >= 0) truncated = true
                        break
                    }
                    val toRead = minOf(buf.size.toLong(), remain).toInt()
                    val n = ins.read(buf, 0, toRead)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n.toLong()
                }
            }
            val text = out.toString(Charsets.UTF_8.name())
            return if (truncated) "$text\n…（记忆超过 ${cap / 1024}KB，已截断）" else text
        }

        /** 校验记忆键名：仅允许字母/数字/中文及 . _ -，禁止路径分隔符、..、前导点与超长键名 */
        fun validateKey(rawKey: String?): Result<String> {
            val key = rawKey?.trim() ?: return Result.failure(IllegalArgumentException("记忆键名不能为空"))
            if (key.isEmpty()) return Result.failure(IllegalArgumentException("记忆键名不能为空"))
            if (key.length > MAX_KEY_LEN) {
                return Result.failure(IllegalArgumentException("记忆键名长度不能超过 $MAX_KEY_LEN 字符"))
            }
            if (key == "." || key == ".." || key.startsWith(".") || key.contains("..") ||
                key.contains('/') || key.contains('\\') || key.contains('\u0000')
            ) {
                return Result.failure(IllegalArgumentException("记忆键名不能以点开头或包含路径分隔符、.."))
            }
            if (!MEMORY_KEY_REGEX.matches(key)) {
                return Result.failure(IllegalArgumentException("记忆键名仅允许字母、数字、中文及 . _ -"))
            }
            return Result.success(key)
        }
    }
}
