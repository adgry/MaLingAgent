package cn.adgry.maling.agent

import cn.adgry.maling.AgentFailureInfo
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.DraftRepo
import cn.adgry.maling.data.FileCheckpointRepo
import cn.adgry.maling.provider.ModelKind
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.tools.BuiltinTools
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

class Wave3EngineAndDraftTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun tearDown() {
        ModelRegistry.setOverrides(emptyMap())
    }

    // ============ ModelRegistry (#41 P1 #6) ============

    @Test
    fun modelRegistryRecognizesDeepSeekV4V3AndGpt6OneMillionContext() {
        val ds4 = ModelRegistry.lookup("deepseek-v4-1-flash-1017")
        assertEquals(ModelKind.CHAT, ds4.kind)
        assertEquals(true, ds4.tools)
        assertTrue(ds4.reasoning)
        assertEquals(1_048_576, ds4.contextLength)

        val ds3 = ModelRegistry.lookup("deepseek-v3.2-exp")
        assertEquals(ModelKind.CHAT, ds3.kind)
        assertEquals(true, ds3.tools)
        assertTrue(ds3.reasoning)
        assertEquals(131_072, ds3.contextLength)

        val dsCoder = ModelRegistry.lookup("deepseek-coder-v2")
        assertEquals(false, dsCoder.tools)

        val gpt6 = ModelRegistry.lookup("gpt-6-luna")
        assertEquals(ModelKind.CHAT, gpt6.kind)
        assertEquals(true, gpt6.tools)
        assertTrue(gpt6.vision)
        assertTrue(gpt6.reasoning)
        assertEquals(1_048_576, gpt6.contextLength)

        // 非聊天模型规则仍在最前，deepseek-embedding 不会误判为聊天模型
        assertEquals(ModelKind.OTHER, ModelRegistry.kindOf("deepseek-embedding-v1"))
        assertFalse(ModelRegistry.isChatModel("deepseek-embedding-v1"))
    }

    // ============ DraftRepo (W4-7) ============

    @Test
    fun draftRepoPersistsClearsListsAndRejectsTraversalIds() {
        val dir = tmp.newFolder("drafts")
        val repo = DraftRepo(dir)

        assertNull(repo.load("s-1"))
        assertTrue(repo.draftSessionIds().isEmpty())

        repo.save("s-1", "草稿正文 hello", listOf("notes/a.md", "notes/a.md", "  img.png "))
        val loaded = repo.load("s-1")
        assertNotNull(loaded)
        assertEquals("草稿正文 hello", loaded!!.text)
        assertEquals(listOf("notes/a.md", "img.png"), loaded.attachedRelPaths)
        assertTrue(loaded.updatedAt > 0L)
        assertEquals(setOf("s-1"), repo.draftSessionIds())

        // 仅附件无文本也保留草稿
        repo.save("s-2", "   ", listOf("report.pdf"))
        assertNotNull(repo.load("s-2"))
        assertEquals(setOf("s-1", "s-2"), repo.draftSessionIds())

        // 保存空白正文且无附件时自动删除草稿文件
        repo.save("s-1", "   ", emptyList())
        assertNull(repo.load("s-1"))
        assertEquals(setOf("s-2"), repo.draftSessionIds())

        // 显式 clear 删除文件
        repo.clear("s-2")
        assertNull(repo.load("s-2"))
        assertTrue(repo.draftSessionIds().isEmpty())

        // 路径穿越与非法会话 ID 必须被拒绝，不能在目录外创建文件
        val badIds = listOf("", "../escape", "a/b", "a\\b", ".", "..", "id with spaces")
        badIds.forEach { bad ->
            assertFalse("Invalid sessionId should be rejected: $bad", DraftRepo.isValidSessionId(bad))
            repo.save(bad, "evil", emptyList())
            assertNull(repo.load(bad))
        }
        assertFalse(File(tmp.root, "escape.json").exists())
    }

    // ============ AgentEngine A5 Checkpoint Path Extraction ============

    @Test
    fun extractCheckpointTargetPathsHandlesAllMutatingToolsAndIgnoresReadTools() {
        assertEquals(
            listOf("docs/readme.md"),
            AgentEngine.extractCheckpointTargetPaths("fs_write", """{"path":"docs/readme.md","content":"hi"}"""),
        )
        assertEquals(
            listOf("old.txt"),
            AgentEngine.extractCheckpointTargetPaths("fs_delete", """{"path":"old.txt"}"""),
        )
        assertEquals(
            listOf("src/a.txt", "dst/b.txt"),
            AgentEngine.extractCheckpointTargetPaths("fs_move", """{"src":"src/a.txt","dst":"dst/b.txt"}"""),
        )
        assertEquals(
            listOf("dir/old.kt", "dir/new.kt"),
            AgentEngine.extractCheckpointTargetPaths("fs_rename", """{"path":"dir/old.kt","newName":"new.kt"}"""),
        )
        assertEquals(
            listOf("copy_out.txt"),
            AgentEngine.extractCheckpointTargetPaths("fs_copy", """{"src":"orig.txt","dst":"copy_out.txt"}"""),
        )
        // 只读工具或非 FS 工具返回空
        assertTrue(AgentEngine.extractCheckpointTargetPaths("fs_read", """{"path":"a.txt"}""").isEmpty())
        assertTrue(AgentEngine.extractCheckpointTargetPaths("shell_exec", """{"command":"ls"}""").isEmpty())

        // 集成校验：提取的路径能直接喂给 FileCheckpointRepo 捕获快照并回滚
        val ws = tmp.newFolder("ws")
        val cpDir = tmp.newFolder("cps")
        val f = File(ws, "demo.txt").apply { writeText("v1") }
        val cpRepo = FileCheckpointRepo(cpDir)
        val targets = AgentEngine.extractCheckpointTargetPaths("fs_write", """{"path":"demo.txt","content":"v2"}""")
        val cp = cpRepo.captureBeforeChange(ws, targets.single(), "fs_write", "sess-1")
        assertNotNull(cp)
        f.writeText("v2")
        assertTrue(cpRepo.rollback(ws, cp!!.id).isSuccess)
        assertEquals("v1", f.readText())
    }

    // ============ AgentEngine W4-7 Transient Retry Decision Logic ============

    @Test
    fun decideStreamRetryRetriesTransientAtZeroTokensAndPreservesPartialOutput() {
        // 0 token + 瞬态 IO / 408 / 500 / 502 / 503 / 504 / 529 -> 自动重试最多 2 次，退避 1500ms / 3500ms
        val transientErrors = listOf(
            SocketTimeoutException("Read timed out"),
            IOException("Connection reset"),
            IOException("HTTP 408: Request Timeout"),
            IOException("HTTP 500: Internal Server Error"),
            IOException("HTTP 502: Bad Gateway"),
            IOException("HTTP 503: Service Unavailable"),
            IOException("HTTP 504: Gateway Timeout"),
            IOException("HTTP 529: Overloaded"),
        )
        transientErrors.forEach { err ->
            assertEquals(
                "Expected RETRY_TRANSIENT for $err at attempt 0",
                AgentEngine.RetryDecision.RETRY_TRANSIENT,
                AgentEngine.decideStreamRetry(err, hasPartialOutput = false, attemptIndex = 0),
            )
            assertEquals(
                "Expected RETRY_TRANSIENT for $err at attempt 1",
                AgentEngine.RetryDecision.RETRY_TRANSIENT,
                AgentEngine.decideStreamRetry(err, hasPartialOutput = false, attemptIndex = 1),
            )
            assertEquals(
                "Expected ABORT_FATAL after max retries for $err",
                AgentEngine.RetryDecision.ABORT_FATAL,
                AgentEngine.decideStreamRetry(err, hasPartialOutput = false, attemptIndex = 2),
            )
        }
        assertEquals(1500L, AgentEngine.transientRetryDelayMs(0))
        assertEquals(3500L, AgentEngine.transientRetryDelayMs(1))

        // HTTP 429 -> RETRY_RATE_LIMIT（触发 KeyRotator 轮转）
        assertEquals(
            AgentEngine.RetryDecision.RETRY_RATE_LIMIT,
            AgentEngine.decideStreamRetry(IOException("HTTP 429: Too Many Requests"), hasPartialOutput = false, attemptIndex = 0),
        )

        // 已输出部分可见内容时，任何错误都不清空重试，而是 ABORT_KEEP_PARTIAL 交由恢复条继续生成
        assertEquals(
            AgentEngine.RetryDecision.ABORT_KEEP_PARTIAL,
            AgentEngine.decideStreamRetry(SocketTimeoutException("stream dropped"), hasPartialOutput = true, attemptIndex = 0),
        )
        assertEquals(
            AgentEngine.RetryDecision.ABORT_KEEP_PARTIAL,
            AgentEngine.decideStreamRetry(IOException("HTTP 502: Bad Gateway"), hasPartialOutput = true, attemptIndex = 0),
        )

        // 不可重试的客户端错误 (401/403/404) 或取消异常 -> 立刻 ABORT_FATAL
        assertEquals(
            AgentEngine.RetryDecision.ABORT_FATAL,
            AgentEngine.decideStreamRetry(IOException("HTTP 401: Unauthorized"), hasPartialOutput = false, attemptIndex = 0),
        )
        assertEquals(
            AgentEngine.RetryDecision.ABORT_FATAL,
            AgentEngine.decideStreamRetry(IOException("HTTP 403: Forbidden"), hasPartialOutput = false, attemptIndex = 0),
        )
        assertEquals(
            AgentEngine.RetryDecision.ABORT_FATAL,
            AgentEngine.decideStreamRetry(CancellationException("user stopped"), hasPartialOutput = false, attemptIndex = 0),
        )
    }

    // ============ Wave 4B: PermissionLevel P1-B & AgentFailureInfo P1-A ============

    @Test
    fun permissionResolverDoesNotMidWordTruncateToolDescriptions() {
        val settings = AppSettings(permissionDefault = "ASK")
        val fsWriteDecision = PermissionResolver.resolve(
            def = BuiltinTools.fsWrite,
            settings = settings,
            sessionAllows = emptySet(),
            outsideWorkspaceWrite = false,
        )
        assertEquals(PermissionLevel.ASK, fsWriteDecision.level)
        assertFalse("Description must not be chopped mid-word at 'And': ${fsWriteDecision.reason}", fsWriteDecision.reason.endsWith("And"))
        assertTrue(
            "Full Android sandbox description should be preserved: ${fsWriteDecision.reason}",
            fsWriteDecision.reason.contains("Android 应用沙箱权限限制"),
        )

        // 超长（>90 字符）说明按首句中文句号自然截断，不半截断词
        val longDesc = "在内置 Linux 沙箱中执行用户指定的命令并捕获完整输出。该操作支持 PRoot Ubuntu 与 Termux 环境，运行期间可能会修改工作区文件或消耗较多内存与 CPU 资源，请务必确认后再放行。"
        val longTool = ToolDef(
            name = "custom_long",
            description = longDesc,
            parameters = buildJsonObject {},
            risk = ToolDef.Risk.HIGH,
        ) { "OK" }
        val longDecision = PermissionResolver.resolve(longTool, settings, emptySet(), outsideWorkspaceWrite = false)
        assertEquals(PermissionLevel.ASK, longDecision.level)
        assertTrue(longDecision.reason.endsWith("在内置 Linux 沙箱中执行用户指定的命令并捕获完整输出。"))
    }

    @Test
    fun agentFailureInfoDistinguishesPreTtftStopFromPartialStop() {
        val preTtft = AgentFailureInfo(
            sessionId = "sess-1",
            reason = "已停止生成",
            hasPartialOutput = false,
            msgId = null,
        )
        assertFalse(preTtft.hasPartialOutput)
        assertNull(preTtft.msgId)
        assertEquals("已停止生成", preTtft.reason)

        val midStream = AgentFailureInfo(
            sessionId = "sess-1",
            reason = "已停止生成，可继续输出或重试本轮",
            hasPartialOutput = true,
            msgId = "msg-42",
        )
        assertTrue(midStream.hasPartialOutput)
        assertEquals("msg-42", midStream.msgId)
    }
}
