package cn.adgry.maling.tools

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.WorkspaceRagIndex
import cn.adgry.maling.util.JsonArg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 工作区离线 BM25 知识库检索工具（`workspace_rag_search`）与共享索引实例管理器。
 */
object RagTools {

    const val TOOL_NAME = "workspace_rag_search"
    const val INDEX_FILE_NAME = "rag_index.json"

    private const val DEFAULT_TOP_K = 6
    private const val MAX_TOOL_TOP_K = 12
    private const val MAX_TOOL_OUTPUT_CHARS = 12_000

    private val indexLock = Any()

    @Volatile
    private var cachedRootPath: String? = null

    @Volatile
    private var cachedIndexFilePath: String? = null

    @Volatile
    private var cachedIndex: WorkspaceRagIndex? = null

    private fun obj(block: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

    /**
     * 获取与当前规范化工作区路径和索引文件严格隔离绑定的共享 [WorkspaceRagIndex] 实例；
     * 工作区目录变更时自动切换新实例并丢弃旧工作区缓存，供工具调用与会话 `@知识库` 注入共用。
     */
    fun getIndex(
        workspaceRoot: File = BuiltinTools.workspaceRoot(),
        filesDir: File = BuiltinTools.appContext().filesDir,
    ): WorkspaceRagIndex {
        val canonicalRoot = runCatching { workspaceRoot.canonicalFile }.getOrDefault(workspaceRoot.absoluteFile)
        val rootPath = canonicalRoot.path
        val indexFile = File(filesDir, INDEX_FILE_NAME)
        val indexPath = runCatching { indexFile.canonicalPath }.getOrDefault(indexFile.absolutePath)

        val existing = cachedIndex
        if (existing != null && cachedRootPath == rootPath && cachedIndexFilePath == indexPath) {
            return existing
        }
        return synchronized(indexLock) {
            val again = cachedIndex
            if (again != null && cachedRootPath == rootPath && cachedIndexFilePath == indexPath) {
                again
            } else {
                WorkspaceRagIndex(workspaceRoot = canonicalRoot, indexFile = indexFile).also { created ->
                    cachedRootPath = rootPath
                    cachedIndexFilePath = indexPath
                    cachedIndex = created
                }
            }
        }
    }

    /**
     * 纯 JVM 可测试的检索执行核心：每次检索前自动执行低开销增量 `rebuildIndex(force = false)`，
     * 再执行 BM25+ 查询并输出带 `[来源: path#Lstart-Lend]` 引用的文本块。
     */
    internal fun executeSearch(
        index: WorkspaceRagIndex,
        query: String,
        topK: Int = DEFAULT_TOP_K,
    ): String {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return "ERROR: 缺少 query 参数"
        val limit = topK.coerceIn(1, MAX_TOOL_TOP_K)
        val stats = index.rebuildIndex(force = false)
        val hits = index.search(cleaned, topK = limit)
        if (hits.isEmpty()) {
            return "工作区知识库未检索到与 \"$cleaned\" 匹配的片段" +
                "（已索引 ${stats.indexedFileCount} 个文件，${stats.totalChunks} 个片段）。"
        }
        val body = index.formatPromptContext(hits, maxChars = MAX_TOOL_OUTPUT_CHARS)
        return "工作区知识库命中 ${hits.size} 条" +
            "（已索引 ${stats.indexedFileCount} 个文件，${stats.totalChunks} 个片段）：\n\n$body"
    }

    val workspaceRagSearch = ToolDef(
        name = TOOL_NAME,
        description = "在当前工作区离线知识库中执行 BM25 全文检索（支持中英文代码、Markdown、纯文本与 Word/PPT/Excel 文档），返回带 [来源: 文件#L起-L止] 精确定位的高相关片段。",
        parameters = obj {
            put("type", "object")
            put(
                "properties",
                obj {
                    put(
                        "query",
                        obj {
                            put("type", "string")
                            put("description", "要检索的关键词或问题（支持中英文混合）")
                        },
                    )
                    put(
                        "top_k",
                        obj {
                            put("type", "integer")
                            put("description", "返回最相关片段数，默认 6（范围 1~12）")
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("query")) })
        },
        risk = ToolDef.Risk.LOW,
    ) { args ->
        val query = JsonArg.string(args, "query")?.trim().orEmpty()
        if (query.isEmpty()) return@ToolDef "ERROR: 缺少 query 参数"
        val topK = (JsonArg.int(args, "top_k") ?: DEFAULT_TOP_K).coerceIn(1, MAX_TOOL_TOP_K)
        withContext(Dispatchers.IO) {
            executeSearch(getIndex(), query, topK)
        }
    }
}
