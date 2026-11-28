package cn.adgry.maling.agent

import cn.adgry.maling.AgentFailureInfo
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.DraftRepo
import cn.adgry.maling.data.FileCheckpointRepo
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ModelKind
import cn.adgry.maling.provider.ModelMeta
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.service.AgentForegroundService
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

    // ============ Wave 5: FGS Lifecycle, Custom Tool Shell Quoting, Usage, Checkpoints, Title & ModelRegistry ============

    @Test
    fun fgsLifecycleDefersFastStopSuppressesAfterRejectAndMatchesToolCallId() {
        var fakeNow = 10_000L
        val state = AgentForegroundService.FgsLifecycleState(clock = { fakeNow })

        // 1. 新任务启动 -> 发出 START_FGS；在 onStartCommand 尚未回调前就快速失败/停止 -> 挂起停止而非立刻 stopService
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.START_FGS, state.decideStartOrUpdate(isNewRun = true))
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.SKIP_IN_FLIGHT, state.decideStartOrUpdate(isNewRun = false))
        assertEquals(AgentForegroundService.FgsLifecycleState.StopAction.DEFER_UNTIL_ON_START, state.decideStop())
        assertTrue(state.pendingStop)

        // 2. onStartCommand 到达：必须先调用 startForeground，随后立即自停
        val cmdDecision = state.onStartCommandEnter(isInternalStopAction = false)
        assertTrue(cmdDecision.mustCallStartForegroundFirst)
        assertTrue(cmdDecision.shouldStopImmediatelyAfter)
        state.onStartCommandHandled(promoted = true, stoppedImmediately = true)
        assertFalse(state.isServiceRunning)
        assertFalse(state.startRequested)
        assertFalse(state.pendingStop)

        // 3. 即使收到 ACTION_INTERNAL_STOP，也必须先 startForeground 再停止
        val internalStopDecision = state.onStartCommandEnter(isInternalStopAction = true)
        assertTrue(internalStopDecision.mustCallStartForegroundFirst)
        assertTrue(internalStopDecision.shouldStopImmediatelyAfter)

        // 4. OS 拒绝后台拉起 -> 本轮剩余期间抑制 FGS 重试（退化为 FALLBACK_NOTIFY），直到新一轮 isNewRun=true 重置
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.START_FGS, state.decideStartOrUpdate(isNewRun = true))
        state.onStartServiceFailed()
        assertTrue(state.fgsSuppressedForRun)
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.FALLBACK_NOTIFY, state.decideStartOrUpdate(isNewRun = false))
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.START_FGS, state.decideStartOrUpdate(isNewRun = true))
        assertFalse(state.fgsSuppressedForRun)

        // 5. 正常运行态 -> 原位刷新；onTimeout 触发后同样抑制本轮重复拉起
        val normalEnter = state.onStartCommandEnter(isInternalStopAction = false)
        assertTrue(normalEnter.mustCallStartForegroundFirst)
        assertFalse(normalEnter.shouldStopImmediatelyAfter)
        state.onStartCommandHandled(promoted = true, stoppedImmediately = false)
        assertTrue(state.isServiceRunning)
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.UPDATE_IN_PLACE, state.decideStartOrUpdate(isNewRun = false))
        state.onTimeout()
        assertFalse(state.isServiceRunning)
        assertTrue(state.fgsSuppressedForRun)
        assertEquals(AgentForegroundService.FgsLifecycleState.StartAction.FALLBACK_NOTIFY, state.decideStartOrUpdate(isNewRun = false))

        // 6. 审批通知 toolCallId 精确匹配校验（防止旧通知误放行新工具）
        assertTrue(AgentForegroundService.matchesPendingApproval("tc-1", "tc-1"))
        assertFalse(AgentForegroundService.matchesPendingApproval("tc-old", "tc-new"))
        assertTrue(AgentForegroundService.matchesPendingApproval(null, "tc-new"))
        assertFalse(AgentForegroundService.matchesPendingApproval("tc-1", null))
    }

    @Test
    fun renderCustomToolCommandPreventsDoubleAndSingleQuoteShellInjection() {
        // 双引号内部插值：阻断 $()、反引号、破双引号与反斜杠逃逸注入
        assertEquals(
            "echo \"hello \\\$(id)\"",
            renderCustomToolCommand("echo \"hello {{name}}\"", "{\"name\":\"\$(id)\"}"),
        )
        assertEquals(
            "echo \"hello \\\"; rm -rf /; #\"",
            renderCustomToolCommand("echo \"hello {{name}}\"", "{\"name\":\"\\\"; rm -rf /; #\"}"),
        )
        assertEquals(
            "echo \"hello \\\\\\\$(whoami) \\`uname\\`\"",
            renderCustomToolCommand("echo \"hello {{name}}\"", "{\"name\":\"\\\\\$(whoami) `uname`\"}"),
        )
        assertEquals(
            "curl \"https://api.example.com/\\\$(id)?k=1\"",
            renderCustomToolCommand("curl \"https://api.example.com/{{q}}?k=1\"", "{\"q\":\"\$(id)\"}"),
        )

        // 独立占位符（无引号 / 整段 "{{var}}" / 整段 '{{var}}'）继续使用 POSIX 单引号包裹
        assertEquals(
            "echo 'world; id'",
            renderCustomToolCommand("echo {{name}}", "{\"name\":\"world; id\"}"),
        )
        assertEquals(
            "echo '\$(id)'",
            renderCustomToolCommand("echo \"{{name}}\"", "{\"name\":\"\$(id)\"}"),
        )

        // 更大单引号字符串内部插值：仅对单引号执行 '\'' 转义
        assertEquals(
            "echo 'hello x'\\''; id; #'",
            renderCustomToolCommand("echo 'hello {{name}}'", "{\"name\":\"x'; id; #\"}"),
        )
    }

    @Test
    fun mergeUsageUsesMaxOfAcrossCumulativeAndSplitFrames() {
        // OpenAI 累计多帧不重复累加
        val u1 = AgentEngine.mergeUsage(0L, 0L, 0L, 500L, 20L, 100L)
        val u2 = AgentEngine.mergeUsage(u1.first, u1.second, u1.third, 500L, 45L, 100L)
        assertEquals(Triple(500L, 45L, 100L), u2)

        // Anthropic message_start(in, 0, cached) + message_delta(0, out, 0) 合并精确
        val a1 = AgentEngine.mergeUsage(0L, 0L, 0L, 8600L, 0L, 8000L)
        val a2 = AgentEngine.mergeUsage(a1.first, a1.second, a1.third, 0L, 240L, 0L)
        assertEquals(Triple(8600L, 240L, 8000L), a2)
    }

    @Test
    fun sanitizeStreamedToolCallsDropsHalfJsonAndCleanupDeletesFailedToolCheckpoints() {
        val calls = listOf(
            ToolCall("c1", "fs_read", "{\"path\":\"a.txt\"}"),
            ToolCall("c2", "fs_write", "{\"path\":\"broken"),
            ToolCall("c3", "", "{}"),
            ToolCall("c4", "fs_list", "{}"),
        )
        val sanitized = AgentEngine.sanitizeStreamedToolCalls(calls)
        assertEquals(listOf("c1", "c4"), sanitized.map { it.id })

        // 工具执行返回 ERROR 时必须清理该次预捕获的悬空检查点（防 existedBefore=false 误删后续用户文件）
        val ws = tmp.newFolder("ws_cp")
        val cpDir = tmp.newFolder("cp_cleanup")
        val cpRepo = FileCheckpointRepo(cpDir)

        val cpFail = cpRepo.captureBeforeChange(ws, "never_created.txt", "fs_write", "sess-err")!!
        assertNotNull(cpRepo.get(cpFail.id))
        val keptOnError = AgentEngine.cleanupCheckpointsOnToolResult(cpRepo, listOf(cpFail.id), "ERROR: permission denied")
        assertFalse(keptOnError)
        assertNull("Dangling checkpoint from failed tool must be deleted", cpRepo.get(cpFail.id))

        val cpOk = cpRepo.captureBeforeChange(ws, "created.txt", "fs_write", "sess-ok")!!
        val keptOnSuccess = AgentEngine.cleanupCheckpointsOnToolResult(cpRepo, listOf(cpOk.id), "OK: 已写入 created.txt")
        assertTrue(keptOnSuccess)
        assertNotNull(cpRepo.get(cpOk.id))
    }

    @Test
    fun deriveAutoSessionTitleStripsLeadingFileMentions() {
        assertEquals("帮我看图", AppViewModel.deriveAutoSessionTitle("@annotated_179586749.jpg\n帮我看图"))
        assertEquals("总结重点", AppViewModel.deriveAutoSessionTitle("@a.png @docs/spec.md 总结重点"))
        assertEquals("@annotated_179586749", AppViewModel.deriveAutoSessionTitle("@annotated_179586749.jpg"))
        assertEquals("分析一下 @report.md", AppViewModel.deriveAutoSessionTitle("分析一下 @report.md"))
        assertEquals("新会话", AppViewModel.deriveAutoSessionTitle("   \n  "))
    }

    @Test
    fun compactTurnsSafeAvoidsAdjacentSameRolesAndUses65PercentThreshold() {
        assertEquals(0.65, AgentEngine.AUTO_COMPACT_TRIGGER_RATIO, 0.0001)
        val turns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "u1"),
            ChatTurn("assistant", "a1"),
            ChatTurn("user", "u2"),
            ChatTurn("assistant", "a2"),
            ChatTurn("user", "u3"),
            ChatTurn("assistant", "a3"),
            ChatTurn("user", "u4"),
            ChatTurn("assistant", "a4"),
            ChatTurn("user", "u5"),
            ChatTurn("assistant", "a5"),
        )
        // head 结束于 user(u1), tail 开始于 assistant(a4) -> 桥接不得产生相邻同角色
        val compacted = AgentEngine.compactTurnsSafe(turns, keepHeadGroups = 1, keepTailGroups = 3)
        val conv = compacted.filter { it.role != "system" }
        for (i in 1 until conv.size) {
            val prev = conv[i - 1].role
            val curr = conv[i].role
            assertFalse("Adjacent same role $prev -> $curr at index $i: $conv", prev == curr && prev != "tool")
            assertFalse("Direct tool -> user transition at index $i: $conv", prev == "tool" && curr == "user")
        }
    }

    @Test
    fun modelRegistryUsesWordBoundariesForOpenAiOSeries() {
        listOf("o1", "o1-mini", "o3-mini", "openai/o4-mini-high").forEach { id ->
            val meta = ModelRegistry.lookupDefault(id)
            assertEquals("$id should support tools", true, meta.tools)
            assertTrue("$id should be marked reasoning", meta.reasoning)
        }
        listOf("foo1-chat", "pro3-mini", "turbo4", "mimo3-pro").forEach { id ->
            assertEquals("$id must not false-match OpenAI o1/o3/o4", ModelMeta.UNKNOWN, ModelRegistry.lookupDefault(id))
        }
    }

    // ============ Wave 6B: #94 P1 regenerateFrom / regenerateWithModel on user turns ============

    @Test
    fun resolveRegenerateUserIndexHandlesUserTurnOneAndLaterTurnsForIssue94() {
        // Turn 1 首 token 前失败/停止移除空壳，仅剩尾部 user 消息：必须直接命中 idx=0（不能返回 -1）
        val turn1Only = listOf(Message(id = "u1", role = "user", content = "第一轮提问"))
        assertEquals(0, AppViewModel.resolveRegenerateUserIndex(turn1Only, "u1"))

        // Turn 2 首 token 前失败/停止移除空壳，尾部为 u2：必须命中 idx=2（不能错误重发 u1！）
        val turn2Pending = listOf(
            Message(id = "u1", role = "user", content = "第一轮"),
            Message(id = "a1", role = "assistant", content = "第一轮回答"),
            Message(id = "u2", role = "user", content = "第二轮失败提问"),
        )
        assertEquals(2, AppViewModel.resolveRegenerateUserIndex(turn2Pending, "u2"))

        // 正常 assistant 消息仍正确回退至其前一条 user
        val normalConv = turn2Pending + Message(id = "a2", role = "assistant", content = "第二轮回答")
        assertEquals(2, AppViewModel.resolveRegenerateUserIndex(normalConv, "a2"))
        assertEquals(0, AppViewModel.resolveRegenerateUserIndex(normalConv, "a1"))

        // 不存在的消息或前面无 user 的首条 assistant 返回 -1
        assertEquals(-1, AppViewModel.resolveRegenerateUserIndex(normalConv, "missing"))
        val assistantFirst = listOf(Message(id = "first", role = "assistant", content = "开场白"))
        assertEquals(-1, AppViewModel.resolveRegenerateUserIndex(assistantFirst, "first"))
    }

    // ============ Wave 7: #102 P2 #11 Repeated ./ Normalization & #105 P1 Cold-Launch Shortcut Guard ============

    @Test
    fun normalizePinnedWorkspaceRelPathStripsRepeatedDotSlashAndBlocksEscapes() {
        val outside = tmp.newFolder("w7_outside")
        File(outside, "secret.txt").writeText("secret")
        val ws = tmp.newFolder("w7_ws")
        val docs = File(ws, "docs").apply { mkdirs() }
        File(docs, "spec.md").writeText("hello")
        File(ws, ".env").writeText("KEY=1")

        assertEquals("docs/spec.md", AppViewModel.stripRepeatedDotSlash("././docs/spec.md"))
        assertEquals("docs/spec.md", AppViewModel.stripRepeatedDotSlash(".\\.\\docs\\spec.md"))
        assertEquals("docs/spec.md", AppViewModel.normalizePinnedWorkspaceRelPath("././docs/spec.md", ws))
        assertNull(AppViewModel.normalizePinnedWorkspaceRelPath("././../w7_outside/secret.txt", ws))
        assertNull(AppViewModel.normalizePinnedWorkspaceRelPath(".env", ws))
        assertNull(AppViewModel.normalizePinnedWorkspaceRelPath("nonexistent.md", ws))
    }

    @Test
    fun shouldAutoSelectFirstLoadedSessionRespectsExplicitNewChatShortcut() {
        val loaded = listOf(ChatSession(id = "old-1", title = "历史会话"))
        val blank = ChatSession(id = "new-1", title = "新会话")

        assertTrue(AppViewModel.shouldAutoSelectFirstLoadedSession(curActive = null, loaded = loaded, explicitNewChatRequested = false))
        assertFalse(AppViewModel.shouldAutoSelectFirstLoadedSession(curActive = null, loaded = loaded, explicitNewChatRequested = true))
        assertFalse(AppViewModel.shouldAutoSelectFirstLoadedSession(curActive = blank, loaded = loaded, explicitNewChatRequested = true))
        assertFalse(AppViewModel.shouldAutoSelectFirstLoadedSession(curActive = loaded.first(), loaded = loaded, explicitNewChatRequested = false))
        assertFalse(AppViewModel.shouldAutoSelectFirstLoadedSession(curActive = null, loaded = emptyList(), explicitNewChatRequested = false))
    }
}
