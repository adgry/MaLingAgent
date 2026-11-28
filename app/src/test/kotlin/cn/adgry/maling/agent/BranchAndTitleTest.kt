package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.SessionRepo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class BranchAndTitleTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun multiBranchEditAndSwitchRoundTripPreservesTailsAndBoundary() {
        val initial = listOf(
            Message(id = "u1", role = "user", content = "写一首关于秋天的诗", timestamp = 100L),
            Message(id = "a1", role = "assistant", content = "秋风起兮白云飞", timestamp = 110L),
            Message(id = "u2", role = "user", content = "改写成七言绝句", timestamp = 200L),
            Message(id = "a2", role = "assistant", content = "落叶满阶红不扫", timestamp = 210L),
        )

        // Edit u1 -> creates branch 2 while preserving branch 1 + full tail [a1, u2, a2]
        val edit1 = ConversationBranchHelper.createBranchOnEdit(
            messages = initial,
            targetMsgId = "u1",
            newContent = "写一首关于冬雪的诗",
            currentBoundaryMsgId = "a1",
            nowMs = 300L,
        )!!
        assertEquals(1, edit1.messages.size)
        assertEquals("写一首关于冬雪的诗", edit1.editedMessage.content)
        assertEquals(2, edit1.editedMessage.branches.size)
        assertEquals(1, edit1.editedMessage.activeBranchIndex)
        assertNull("Boundary inside old tail should clear on branch switch", edit1.contextBoundaryMsgId)

        // Simulate assistant reply on branch 2
        val branch2Live = edit1.messages + Message(id = "a1_b2", role = "assistant", content = "忽如一夜春风来", timestamp = 310L)

        // Switch back to branch 1 (delta = -1) — restores branch 1's saved contextBoundaryMsgId ("a1")!
        val backTo1 = ConversationBranchHelper.switchBranch(
            messages = branch2Live,
            targetMsgId = "u1",
            delta = -1,
            currentBoundaryMsgId = null,
        )!!
        assertEquals(0, backTo1.activeIndex)
        assertEquals(2, backTo1.totalCount)
        assertEquals(4, backTo1.messages.size)
        assertEquals("写一首关于秋天的诗", backTo1.messages[0].content)
        assertEquals("a1", backTo1.messages[1].id)
        assertEquals("a2", backTo1.messages[3].id)
        assertEquals("Branch 1's contextBoundaryMsgId must be restored", "a1", backTo1.contextBoundaryMsgId)
        // Active branch entry stores empty tailMessages to avoid duplicate JSON serialization
        assertTrue(backTo1.messages[0].branches[0].tailMessages.isEmpty())
        assertEquals(1, backTo1.messages[0].branches[1].tailMessages.size)

        // Switch forward to branch 2 (delta = +1)
        val backTo2 = ConversationBranchHelper.switchBranch(
            messages = backTo1.messages,
            targetMsgId = "u1",
            delta = +1,
            currentBoundaryMsgId = "a1",
        )!!
        assertEquals(1, backTo2.activeIndex)
        assertEquals(2, backTo2.messages.size)
        assertEquals("写一首关于冬雪的诗", backTo2.messages[0].content)
        assertEquals("a1_b2", backTo2.messages[1].id)
        assertNull("Boundary on inactive branch must clear", backTo2.contextBoundaryMsgId)

        // Out-of-range delta returns null cleanly
        assertNull(ConversationBranchHelper.switchBranch(backTo2.messages, "u1", +1))
    }

    @Test
    fun nestedBranchesSurviveOuterBranchRoundTripAndCapAtMaxBranches() {
        val base = listOf(
            Message(id = "u1", role = "user", content = "外层 A", timestamp = 1L),
            Message(id = "a1", role = "assistant", content = "答 A", timestamp = 2L),
            Message(id = "u2", role = "user", content = "内层 1", timestamp = 3L),
            Message(id = "a2", role = "assistant", content = "答内层 1", timestamp = 4L),
        )
        // Create nested branch on u2
        val innerEdit = ConversationBranchHelper.createBranchOnEdit(base, "u2", "内层 2", nowMs = 5L)!!
        val withInnerReply = innerEdit.messages + Message(id = "a2_b2", role = "assistant", content = "答内层 2", timestamp = 6L)

        // Now branch outer u1 -> B, then switch back to A and verify inner u2 still has both branches!
        val outerEdit = ConversationBranchHelper.createBranchOnEdit(withInnerReply, "u1", "外层 B", nowMs = 7L)!!
        val outerBLive = outerEdit.messages + Message(id = "a1_b", role = "assistant", content = "答 B", timestamp = 8L)
        val backToA = ConversationBranchHelper.switchBranch(outerBLive, "u1", -1)!!
        assertEquals("内层 2", backToA.messages[2].content)
        assertEquals(2, backToA.messages[2].branches.size)
        val backToInner1 = ConversationBranchHelper.switchBranch(backToA.messages, "u2", -1)!!
        assertEquals("内层 1", backToInner1.messages[2].content)
        assertEquals("a2", backToInner1.messages[3].id)

        // Verify maxBranches = 8 eviction
        var cur = listOf(Message(id = "u_cap", role = "user", content = "v0", timestamp = 1L))
        for (i in 1..10) {
            cur = ConversationBranchHelper.createBranchOnEdit(
                messages = cur,
                targetMsgId = "u_cap",
                newContent = "v$i",
                nowMs = i.toLong() + 10L,
                maxBranches = 8,
            )!!.messages
        }
        val msg = cur.single()
        assertEquals(8, msg.branches.size)
        assertEquals(7, msg.activeBranchIndex)
        assertEquals("v10", msg.content)
        assertEquals("v3", msg.branches.first().userContent)
    }

    @Test
    fun legacySessionAndSettingsDeserializeNewWave22FieldsCleanly() {
        val legacyMsg = json.decodeFromString<Message>("""{"id":"m1","role":"user","content":"hi"}""")
        assertTrue(legacyMsg.branches.isEmpty())
        assertEquals(0, legacyMsg.activeBranchIndex)

        val legacySession = json.decodeFromString<ChatSession>("""{"id":"s1","title":"旧对话"}""")
        assertFalse(legacySession.titleCustomized)

        val legacySettings = json.decodeFromString<AppSettings>("""{}""")
        assertTrue(legacySettings.autoGenerateTitle)
        assertTrue("fs_edit" in AppSettings.defaultTools())
    }

    @Test
    fun deriveSmartLocalTitleStripsFillerPrefersMeaningfulHeadingAndCleansOutput() {
        // Prefers meaningful heading in reply (skipping code fences & generic headings)
        val asstWithHeading = """
            ```markdown
            # Not A Real Heading
            ```
            ## 总结
            ### Kotlin 协程取消与结构化并发
            正文内容...
        """.trimIndent()
        assertEquals(
            "Kotlin 协程取消与结构化并发",
            SmartTitleGenerator.deriveSmartLocalTitle("你好，请帮我解释一下协程取消", asstWithHeading),
        )

        // Strips Chinese polite filler prefixes when reply has no heading
        val tZh = SmartTitleGenerator.deriveSmartLocalTitle(
            "你好，麻烦帮我看一下 Android 16 前台服务保活方案：",
            "你可以采用 dataSync 类型的前台服务。",
        )
        assertFalse("Should strip polite filler: $tZh", tZh.startsWith("你好") || tZh.startsWith("麻烦") || tZh.startsWith("帮我"))
        assertTrue(tZh.contains("Android 16"))
        assertTrue(tZh.length <= 18)

        // Strips English polite prefix
        val tEn = SmartTitleGenerator.deriveSmartLocalTitle(
            "Hi, could you please help me debug OkHttp SSE?",
            "Check your readTimeout settings.",
        )
        assertEquals("debug OkHttp SSE", tEn)

        // LLM title sanitizer strips quotes, label prefix, punctuation while keeping snake_case underscores
        val cleaned = SmartTitleGenerator.cleanGeneratedTitle("标题：「Kotlin 协程取消实战」。\n第二行解释")
        assertNotNull(cleaned)
        assertEquals("Kotlin 协程取消实战", cleaned)
        assertEquals(
            "更新 w19_check.json",
            SmartTitleGenerator.cleanGeneratedTitle("「**更新** `w19_check.json`」。"),
        )
    }

    @Test
    fun pruneOldestInactiveBranchPreservesActiveBranchAndSessionRepoKeepsPayloadUnderCap() {
        val bigText = "X".repeat(1200)
        var msgs = listOf(
            Message(id = "u1", role = "user", content = "b1", timestamp = 10L),
            Message(id = "a1", role = "assistant", content = bigText, timestamp = 11L),
        )
        val edit2 = ConversationBranchHelper.createBranchOnEdit(msgs, "u1", "b2", nowMs = 20L)!!
        msgs = edit2.messages + Message(id = "a2", role = "assistant", content = bigText, timestamp = 21L)
        val edit3 = ConversationBranchHelper.createBranchOnEdit(msgs, "u1", "b3_active", nowMs = 30L)!!
        msgs = edit3.messages + Message(id = "a3", role = "assistant", content = "active_reply", timestamp = 31L)

        // Direct prune removes oldest inactive branch (b1) while preserving b2 & active b3
        val (pruned1, didPrune1) = ConversationBranchHelper.pruneOldestInactiveBranch(msgs)
        assertTrue(didPrune1)
        assertEquals(2, pruned1[0].branches.size)
        assertEquals(1, pruned1[0].activeBranchIndex)
        assertEquals("b2", pruned1[0].branches[0].userContent)
        assertEquals("b3_active", pruned1[0].content)

        // Pruning again removes b2 and collapses branches to empty while active branch stays intact
        val (pruned2, didPrune2) = ConversationBranchHelper.pruneOldestInactiveBranch(pruned1)
        assertTrue(didPrune2)
        assertTrue(pruned2[0].branches.isEmpty())
        assertEquals(0, pruned2[0].activeBranchIndex)
        assertEquals("b3_active", pruned2[0].content)
        assertEquals("active_reply", pruned2[1].content)

        // No inactive branches left -> returns false
        val (_, didPrune3) = ConversationBranchHelper.pruneOldestInactiveBranch(pruned2)
        assertFalse(didPrune3)

        // End-to-end SessionRepo.save prunes inactive branches before breaching maxSessionBytes
        val tmpDir = Files.createTempDirectory("maling_branch_prune_test").toFile()
        try {
            val repo = SessionRepo(tmpDir, maxSessionBytes = 2_400L)
            val session = ChatSession(id = "sess_prune_01", title = "分支裁剪测试", messages = msgs)
            repo.save(session)
            val reloaded = repo.get("sess_prune_01")
            assertNotNull("Pruned session must remain readable under maxSessionBytes", reloaded)
            assertEquals("b3_active", reloaded!!.messages[0].content)
            assertEquals("active_reply", reloaded.messages[1].content)
            assertTrue("Inactive branches should be pruned to stay under cap", reloaded.messages[0].branches.size < 3)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
