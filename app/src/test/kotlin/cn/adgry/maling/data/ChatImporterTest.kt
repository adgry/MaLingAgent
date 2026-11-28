package cn.adgry.maling.data

import cn.adgry.maling.preview.ChatExportOptions
import cn.adgry.maling.preview.ChatExportRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ChatImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newRepo(name: String): SessionRepo = SessionRepo(tmp.newFolder(name))

    private fun buildZipBytes(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun chatGptJsonWalksCurrentNodeParentChainPreservesOrderTimestampsAndThoughts() {
        val repo = newRepo("chatgpt_json")
        val payload = """
            [
              {
                "title": "Kotlin 协程并发排查",
                "create_time": 1715000000.5,
                "update_time": 1715000600.25,
                "current_node": "n4",
                "mapping": {
                  "n0": { "id": "n0", "parent": null, "children": ["n1"], "message": null },
                  "n1": {
                    "id": "n1",
                    "parent": "n0",
                    "children": ["n2", "n_alt"],
                    "message": {
                      "author": { "role": "user" },
                      "create_time": 1715000010.0,
                      "content": { "content_type": "text", "parts": ["Flow 和 Channel 的核心区别是什么？"] }
                    }
                  },
                  "n_alt": {
                    "id": "n_alt",
                    "parent": "n1",
                    "children": [],
                    "message": {
                      "author": { "role": "assistant" },
                      "create_time": 1715000015.0,
                      "content": { "content_type": "text", "parts": ["被舍弃的旧分支回复"] }
                    }
                  },
                  "n2": {
                    "id": "n2",
                    "parent": "n1",
                    "children": ["n3"],
                    "message": {
                      "author": { "role": "assistant" },
                      "create_time": 1715000020.0,
                      "metadata": { "model_slug": "o3-mini" },
                      "content": {
                        "content_type": "thoughts",
                        "thoughts": [
                          { "summary": "对比冷热流", "content": "Flow 默认是冷流，Channel 是热通信原语。" }
                        ]
                      }
                    }
                  },
                  "n3": {
                    "id": "n3",
                    "parent": "n2",
                    "children": ["n4"],
                    "message": {
                      "author": { "role": "assistant" },
                      "create_time": 1715000025.0,
                      "metadata": { "model_slug": "gpt-4o" },
                      "content": { "content_type": "text", "parts": ["Flow 是冷流，每次收集重新触发。", "Channel 是热通道，支持多协程通信。"] }
                    }
                  },
                  "n4": {
                    "id": "n4",
                    "parent": "n3",
                    "children": [],
                    "message": {
                      "author": { "role": "user" },
                      "create_time": 1715000100.0,
                      "content": { "content_type": "text", "parts": ["谢谢，明白了！"] }
                    }
                  }
                }
              }
            ]
        """.trimIndent()

        val result = ChatImporter.importText(payload, repo)
        assertEquals(1, result.sessions)
        assertEquals(3, result.messages)
        assertTrue(result.detail.contains("ChatGPT"))

        val session = repo.list().single()
        assertEquals("Kotlin 协程并发排查", session.title)
        assertEquals(1715000000500L, session.createdAt)
        assertEquals(1715000600250L, session.updatedAt)
        assertEquals(3, session.messages.size)

        assertEquals("user", session.messages[0].role)
        assertEquals("Flow 和 Channel 的核心区别是什么？", session.messages[0].content)
        assertEquals(1715000010000L, session.messages[0].timestamp)

        assertEquals("assistant", session.messages[1].role)
        assertTrue(session.messages[1].content.contains("Flow 是冷流"))
        assertTrue(session.messages[1].content.contains("Channel 是热通道"))
        assertFalse(session.messages[1].content.contains("被舍弃的旧分支"))
        assertTrue(session.messages[1].thinking?.contains("对比冷热流") == true)
        assertEquals("gpt-4o", session.messages[1].model)

        assertEquals("user", session.messages[2].role)
        assertEquals("谢谢，明白了！", session.messages[2].content)
    }

    @Test
    fun chatGptZipSniffsConversationsJsonRejectsZipSlipAndEnforcesSizeCap() {
        val repo = newRepo("chatgpt_zip")
        val conversationsJson = """
            [
              {
                "title": "ZIP 导出测试",
                "current_node": "a2",
                "mapping": {
                  "a1": {
                    "id": "a1", "parent": null, "children": ["a2"],
                    "message": { "author": { "role": "user" }, "content": { "content_type": "text", "parts": ["你好 ChatGPT"] } }
                  },
                  "a2": {
                    "id": "a2", "parent": "a1", "children": [],
                    "message": { "author": { "role": "assistant" }, "content": { "content_type": "text", "parts": ["你好！这是来自官方 ZIP 的对话。"] } }
                  }
                }
              }
            ]
        """.trimIndent()

        // 支持位于根目录或子目录中的 conversations.json
        val validZip = buildZipBytes(
            mapOf(
                "export_2026/chat.html" to "<html></html>",
                "export_2026/conversations.json" to conversationsJson,
            ),
        )
        val okRes = ChatImporter.importZipStream(ByteArrayInputStream(validZip), repo)
        assertEquals(1, okRes.sessions)
        assertEquals(2, okRes.messages)
        assertEquals("ZIP 导出测试", repo.list().single().title)

        // 含路径穿越（../conversations.json）的条目必须被跳过拒绝
        val repoSlip = newRepo("chatgpt_zip_slip")
        val slipZip = buildZipBytes(mapOf("../conversations.json" to conversationsJson))
        val slipRes = ChatImporter.importZipStream(ByteArrayInputStream(slipZip), repoSlip)
        assertEquals(0, slipRes.sessions)
        assertTrue(repoSlip.list().isEmpty())

        // 超出上限的 conversations.json 必须中止读取且不 OOM
        val repoCap = newRepo("chatgpt_zip_cap")
        val capRes = ChatImporter.importZipStream(
            input = ByteArrayInputStream(validZip),
            repo = repoCap,
            maxJsonEntryBytes = 64L,
        )
        assertEquals(0, capRes.sessions)
        assertTrue(capRes.detail.contains("大小限制"))
    }

    @Test
    fun chatGptCyclicParentMappingDoesNotInfiniteLoop() {
        val repo = newRepo("chatgpt_cycle")
        val cyclicJson = """
            {
              "title": "环路防护测试",
              "current_node": "n2",
              "mapping": {
                "n1": {
                  "id": "n1", "parent": "n2", "children": ["n2"],
                  "message": { "author": { "role": "user" }, "content": { "content_type": "text", "parts": ["循环测试问题"] } }
                },
                "n2": {
                  "id": "n2", "parent": "n1", "children": ["n1"],
                  "message": { "author": { "role": "assistant" }, "content": { "content_type": "text", "parts": ["循环测试回答"] } }
                }
              }
            }
        """.trimIndent()

        val res = ChatImporter.importJsonText(cyclicJson, repo)
        assertEquals(1, res.sessions)
        assertEquals(2, res.messages)
    }

    @Test
    fun claudeJsonObjectAndArrayExtractThinkingAndTextBlocks() {
        val repo = newRepo("claude_json")
        val claudeArray = """
            [
              {
                "uuid": "c-1",
                "name": "分布式锁审查",
                "created_at": "2026-05-01T10:00:00Z",
                "updated_at": "2026-05-01T10:05:00Z",
                "chat_messages": [
                  {
                    "sender": "human",
                    "text": "帮我检查 Redlock 续租逻辑",
                    "content": [{ "type": "text", "text": "帮我检查 Redlock 续租逻辑" }],
                    "created_at": "2026-05-01T10:00:01Z"
                  },
                  {
                    "sender": "assistant",
                    "text": "fallback text",
                    "content": [
                      { "type": "thinking", "thinking": "先核对看门狗续租超时与 GC 停顿边界。" },
                      { "type": "text", "text": "建议增加单调时钟校验与 fenced token。" }
                    ],
                    "created_at": "2026-05-01T10:00:20Z"
                  }
                ]
              },
              {
                "uuid": "c-2",
                "name": "仅 text 字段兼容",
                "chat_messages": [
                  { "sender": "human", "text": "简短提问" },
                  { "sender": "assistant", "text": "简短回答" }
                ]
              }
            ]
        """.trimIndent()

        val res = ChatImporter.importText(claudeArray, repo)
        assertEquals(2, res.sessions)
        assertEquals(4, res.messages)
        assertTrue(res.detail.contains("Claude"))

        val first = repo.list().first { it.title == "分布式锁审查" }
        assertEquals(2, first.messages.size)
        assertEquals("user", first.messages[0].role)
        assertEquals("帮我检查 Redlock 续租逻辑", first.messages[0].content)
        assertEquals("assistant", first.messages[1].role)
        assertEquals("建议增加单调时钟校验与 fenced token。", first.messages[1].content)
        assertEquals("先核对看门狗续租超时与 GC 停顿边界。", first.messages[1].thinking)
        assertTrue(first.createdAt > 0L)

        // 单个 Claude 会话对象也能直接导入
        val repoSingle = newRepo("claude_single")
        val singleObj = """
            {
              "name": "单对象 Claude",
              "chat_messages": [
                { "sender": "human", "text": "Hi Claude" },
                { "sender": "assistant", "content": [{ "type": "thinking", "thinking": "Step 1" }, { "type": "text", "text": "Hello!" }] }
              ]
            }
        """.trimIndent()
        val singleRes = ChatImporter.importJsonText(singleObj, repoSingle)
        assertEquals(1, singleRes.sessions)
        assertEquals(2, singleRes.messages)
        assertEquals("Step 1", repoSingle.list().single().messages[1].thinking)
    }

    @Test
    fun markdownTranscriptParsesBoldAndHeadingMarkersWhilePreservingFencedCodeBlocks() {
        val repo = newRepo("md_generic")
        val md = """
            # 代码块保留测试

            **我：** 给我一段包含 Markdown 对话示例的代码

            **码灵助手：** 好的，下面是示例（围栏里的标题绝不能被误拆）：

            ```markdown
            ## User
            这不是新的一轮用户输入
            **AI：** 这也不是助手轮次
            ```

            ~~~text
            ### 用户
            波浪线代码围栏内的伪标记同样应原样保留
            ~~~

            ## User
            那第三轮能正常切分吗？

            ### 助手
            完全可以！

            ## 普通二级小节
            这段属于助手回复正文的小节不会被误拆。
        """.trimIndent()

        val res = ChatImporter.importText(md, repo)
        assertEquals(1, res.sessions)
        assertEquals(4, res.messages)
        assertTrue(res.detail.contains("Markdown"))

        val session = repo.list().single()
        assertEquals("代码块保留测试", session.title)
        assertEquals("user", session.messages[0].role)
        assertEquals("给我一段包含 Markdown 对话示例的代码", session.messages[0].content)

        assertEquals("assistant", session.messages[1].role)
        assertTrue(session.messages[1].content.contains("这不是新的一轮用户输入"))
        assertTrue(session.messages[1].content.contains("波浪线代码围栏内的伪标记同样应原样保留"))

        assertEquals("user", session.messages[2].role)
        assertEquals("那第三轮能正常切分吗？", session.messages[2].content)

        assertEquals("assistant", session.messages[3].role)
        assertTrue(session.messages[3].content.contains("## 普通二级小节"))
    }

    @Test
    fun markdownRoundTripRestoresMaLingExportFormatsWithThinkingAndSummary() {
        val original = ChatSession(
            id = "orig_1",
            title = "鸿蒙离线架构设计",
            modelId = "deepseek-chat",
            summary = "前置讨论了零依赖方案与隐私合规。",
            messages = listOf(
                Message(id = "m1", role = "user", content = "如何设计离线全文检索？"),
                Message(
                    id = "m2",
                    role = "assistant",
                    model = "deepseek-chat",
                    thinking = "评估 BM25+ 与 CJK 分词开销。",
                    content = "采用纯 Kotlin BM25+，支持 CJK 单字与双字切分。",
                ),
            ),
        )

        // 1) ChatExportRenderer.renderSessionMarkdown 往返
        val exported1 = ChatExportRenderer.renderSessionMarkdown(
            original,
            ChatExportOptions(includeThinking = true, includeToolSummary = false),
        )
        val repo1 = newRepo("md_rt_renderer")
        val res1 = ChatImporter.importText(exported1, repo1)
        assertEquals(1, res1.sessions)
        assertEquals(2, res1.messages)
        val imported1 = repo1.list().single()
        assertEquals("鸿蒙离线架构设计", imported1.title)
        assertEquals("deepseek-chat", imported1.modelId)
        assertEquals("前置讨论了零依赖方案与隐私合规。", imported1.summary)
        assertEquals("如何设计离线全文检索？", imported1.messages[0].content)
        assertEquals("评估 BM25+ 与 CJK 分词开销。", imported1.messages[1].thinking)
        assertEquals("采用纯 Kotlin BM25+，支持 CJK 单字与双字切分。", imported1.messages[1].content)

        // 2) AppViewModel.renderSessionMarkdown 风格（**用户**（时间）： / **AI**（时间）：）往返
        val exported2 = """
            # 鸿蒙离线架构设计

            > 导出时间：2026-11-28 20:00 · 模型：deepseek-chat

            ## 历史摘要

            前置讨论了零依赖方案与隐私合规。

            ---

            **用户**（2026-11-28 20:01）：

            如何设计离线全文检索？

            **AI**（2026-11-28 20:02）：

            <details>
            <summary>思考过程</summary>

            评估 BM25+ 与 CJK 分词开销。

            </details>

            采用纯 Kotlin BM25+，支持 CJK 单字与双字切分。
        """.trimIndent()
        val repo2 = newRepo("md_rt_vm")
        val res2 = ChatImporter.importText(exported2, repo2)
        assertEquals(1, res2.sessions)
        assertEquals(2, res2.messages)
        val imported2 = repo2.list().single()
        assertEquals("鸿蒙离线架构设计", imported2.title)
        assertEquals("评估 BM25+ 与 CJK 分词开销。", imported2.messages[1].thinking)
        assertEquals("采用纯 Kotlin BM25+，支持 CJK 单字与双字切分。", imported2.messages[1].content)
        assertNotNull(imported2.summary)
    }

    @Test
    fun existingChatboxGenericJsonAndInvalidInputsStillWorkCleanly() {
        val repo = newRepo("legacy_formats")

        val chatbox = """
            {
              "sessions": [
                {
                  "name": "Chatbox 旧会话",
                  "messages": [
                    { "role": "user", "content": "你好" },
                    { "role": "assistant", "contentParts": [{ "type": "text", "text": "收到" }] }
                  ]
                }
              ]
            }
        """.trimIndent()
        val cbRes = ChatImporter.importText(chatbox, repo)
        assertEquals(1, cbRes.sessions)
        assertEquals(2, cbRes.messages)

        val generic = """
            {
              "title": "通用导出",
              "messages": [
                { "role": "user", "content": "问题 A" },
                { "role": "assistant", "content": "回答 A", "thinking": "思考 A" }
              ]
            }
        """.trimIndent()
        val genRes = ChatImporter.importJsonText(generic, repo)
        assertEquals(1, genRes.sessions)
        assertEquals(2, genRes.messages)
        assertEquals("思考 A", repo.list().first { it.title == "通用导出" }.messages[1].thinking)

        val emptyRes = ChatImporter.importText("   ", repo)
        assertEquals(0, emptyRes.sessions)

        val badJson = ChatImporter.importJsonText("{not valid json", repo)
        assertEquals(0, badJson.sessions)
        assertEquals("JSON 解析失败", badJson.detail)

        val plainNoTurns = ChatImporter.importText("# 普通文档\n\n这只是普通笔记，没有对话轮次。", repo)
        assertEquals(0, plainNoTurns.sessions)
        assertNull(ChatImporter.parseTimestampMs(null))
    }
}
