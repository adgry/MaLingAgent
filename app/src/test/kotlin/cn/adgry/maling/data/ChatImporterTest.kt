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
import java.io.StringReader
import java.nio.charset.Charset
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
    fun chatGptZipSniffsConversationsJsonRejectsZipSlipEnforcesEntryAndTotalScanCaps() {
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

        // 支持位于子目录中的 conversations.json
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

        // 超出单条 JSON 大小限制必须中止
        val repoCap = newRepo("chatgpt_zip_cap")
        val capRes = ChatImporter.importZipStream(
            input = ByteArrayInputStream(validZip),
            repo = repoCap,
            maxJsonEntryBytes = 64L,
        )
        assertEquals(0, capRes.sessions)
        assertTrue(capRes.detail.contains("大小限制"))

        // 跳过的大体积无关条目必须计入 totalScanBytes 防 ZIP 炸弹 DoS
        val repoTotalCap = newRepo("chatgpt_zip_bomb")
        val bombZip = buildZipBytes(
            mapOf(
                "junk_padding.bin" to "A".repeat(4096),
                "conversations.json" to conversationsJson,
            ),
        )
        val bombRes = ChatImporter.importZipStream(
            input = ByteArrayInputStream(bombZip),
            repo = repoTotalCap,
            maxTotalScanBytes = 1024L,
        )
        assertEquals(0, bombRes.sessions)
        assertTrue("Expected total size limit error, got: ${bombRes.detail}", bombRes.detail.contains("解压总大小超过安全限制"))

        // 条目数上限防护
        val repoEntries = newRepo("chatgpt_zip_entries")
        val manyZip = buildZipBytes((1..10).associate { "dummy_$it.txt" to "x" })
        val entriesRes = ChatImporter.importZipStream(
            input = ByteArrayInputStream(manyZip),
            repo = repoEntries,
            maxZipEntries = 5,
        )
        assertEquals(0, entriesRes.sessions)
        assertTrue("Expected entry limit error, got: ${entriesRes.detail}", entriesRes.detail.contains("条目数量超过安全限制"))

        // 损坏的压缩包（截断并破坏压缩体字节）必须透出真实压缩包损坏错误（不能静默吞掉）
        val repoCorrupt = newRepo("chatgpt_zip_corrupt")
        val corruptZip = validZip.copyOf(validZip.size / 2).apply {
            if (size > 4) this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte()
        }
        val corruptRes = ChatImporter.importZipStream(ByteArrayInputStream(corruptZip), repoCorrupt)
        assertEquals(0, corruptRes.sessions)
        assertTrue(
            "Expected archive error message, got: ${corruptRes.detail}",
            corruptRes.detail.contains("损坏") || corruptRes.detail.contains("读取压缩包失败"),
        )
    }

    @Test
    fun chatGptCyclicParentMappingAndNonTextPartsAreHandledCleanly() {
        val repo = newRepo("chatgpt_cycle_and_media")
        val payload = """
            [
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
              },
              {
                "title": "纯图片多模态提问",
                "current_node": "m2",
                "mapping": {
                  "m1": {
                    "id": "m1", "parent": null, "children": ["m2"],
                    "message": {
                      "author": { "role": "user" },
                      "content": {
                        "content_type": "multimodal_text",
                        "parts": [
                          { "content_type": "image_asset_pointer", "asset_pointer": "file-service://img-1" }
                        ]
                      }
                    }
                  },
                  "m2": {
                    "id": "m2", "parent": "m1", "children": [],
                    "message": {
                      "author": { "role": "assistant" },
                      "content": { "content_type": "text", "parts": ["这是一张架构图。"] }
                    }
                  }
                }
              }
            ]
        """.trimIndent()

        val res = ChatImporter.importJsonText(payload, repo)
        assertEquals(2, res.sessions)
        assertEquals(4, res.messages)
        val mediaSession = repo.list().first { it.title == "纯图片多模态提问" }
        assertEquals("[图片]", mediaSession.messages[0].content)
        assertEquals("这是一张架构图。", mediaSession.messages[1].content)
    }

    @Test
    fun claudeJsonExtractsThinkingTextStringContentAndToolUseArtifacts() {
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
                    "content": "直接字符串 content 回退测试",
                    "created_at": "2026-05-01T10:00:01Z"
                  },
                  {
                    "sender": "assistant",
                    "content": [
                      { "type": "thinking", "thinking": "先核对看门狗续租超时与 GC 停顿边界。" },
                      { "type": "text", "text": "建议增加单调时钟校验与 fenced token。" },
                      {
                        "type": "tool_use",
                        "name": "artifacts",
                        "input": { "title": "LockGuard.kt", "content": "class LockGuard(val token: Long)" }
                      },
                      { "type": "tool_result", "content": "artifact rendered ok" }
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
        assertEquals("直接字符串 content 回退测试", first.messages[0].content)
        assertEquals("assistant", first.messages[1].role)
        assertTrue(first.messages[1].content.contains("建议增加单调时钟校验"))
        assertTrue(first.messages[1].content.contains("[Artifact: LockGuard.kt]"))
        assertTrue(first.messages[1].content.contains("class LockGuard"))
        assertTrue(first.messages[1].content.contains("[工具结果] artifact rendered ok"))
        assertEquals("先核对看门狗续租超时与 GC 停顿边界。", first.messages[1].thinking)
    }

    @Test
    fun markdownCommonMarkBacktickFenceAndLockedSpeakerStylePreventFalseSplits() {
        // 1) Bold 样式对话：锁定 BOLD 后，助手正文里的 `## Gemini` / `## DeepSeek` / `## User` 与行内 ```` ```foo``` ```` 绝不误拆或吞噬全文
        val repoBold = newRepo("md_bold_locked")
        val boldMd = """
            # 加粗样式与行内代码测试

            **我：** 给我对比一下几个模型，并展示行内三反引号

            **码灵助手：** 下面直接列出对比：
            ```foo``` 是一段行内代码，绝不能被误判为未闭合围栏。

            ## Gemini
            Gemini 适合多模态分析。

            ## DeepSeek
            DeepSeek 适合代码推理。

            ## User
            以上二级标题都在助手正文内，绝不能被误拆成新轮次！

            ```markdown
            **我：** 围栏里的加粗标记也绝不能拆轮次
            ```

            **我：** 收到，谢谢！
        """.trimIndent()

        val boldRes = ChatImporter.importText(boldMd, repoBold)
        assertEquals(1, boldRes.sessions)
        assertEquals(3, boldRes.messages)
        val boldSession = repoBold.list().single()
        assertEquals("user", boldSession.messages[0].role)
        assertEquals("assistant", boldSession.messages[1].role)
        assertTrue(boldSession.messages[1].content.contains("## Gemini"))
        assertTrue(boldSession.messages[1].content.contains("## DeepSeek"))
        assertTrue(boldSession.messages[1].content.contains("## User"))
        assertTrue(boldSession.messages[1].content.contains("**我：** 围栏里的加粗标记也绝不能拆轮次"))
        assertEquals("user", boldSession.messages[2].role)
        assertEquals("收到，谢谢！", boldSession.messages[2].content)

        // 2) Heading 样式对话：锁定 HEADING 后，波浪线围栏内伪标题与正文中普通 `## 小节` 均原样保留
        val repoHeading = newRepo("md_heading_locked")
        val headingMd = """
            # 标题样式与围栏测试

            ## User
            请给一段包含伪标题的示例

            ### 助手
            好的：

            ~~~text
            ### 用户
            波浪线代码围栏内的伪标记同样应原样保留
            ~~~

            ## 普通二级小节
            这段属于助手回复正文的小节不会被误拆。
        """.trimIndent()

        val headingRes = ChatImporter.importText(headingMd, repoHeading)
        assertEquals(1, headingRes.sessions)
        assertEquals(2, headingRes.messages)
        val headingSession = repoHeading.list().single()
        assertTrue(headingSession.messages[1].content.contains("波浪线代码围栏内的伪标记"))
        assertTrue(headingSession.messages[1].content.contains("## 普通二级小节"))
    }

    @Test
    fun markdownRoundTripRestoresMaLingExportFormatsAndDecodesGb18030AndUtf16Bom() {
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
        assertEquals("评估 BM25+ 与 CJK 分词开销。", imported1.messages[1].thinking)

        // GB18030 编码的中文 Markdown 文件自动回退解码
        val gbMd = "# 中文编码回归测试\n\n**我：** 你好世界\n\n**AI：** 正常解析无乱码"
        val gbBytes = gbMd.toByteArray(Charset.forName("GB18030"))
        val repoGb = newRepo("gb18030_md")
        val gbRes = ChatImporter.importBytes(gbBytes, repoGb)
        assertEquals(1, gbRes.sessions)
        assertEquals(2, gbRes.messages)
        assertEquals("中文编码回归测试", repoGb.list().single().title)
        assertEquals("正常解析无乱码", repoGb.list().single().messages[1].content)

        // UTF-16LE BOM 编码自动识别
        val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + gbMd.toByteArray(Charsets.UTF_16LE)
        val repoUtf16 = newRepo("utf16_md")
        val utf16Res = ChatImporter.importBytes(utf16Bytes, repoUtf16)
        assertEquals(1, utf16Res.sessions)
        assertEquals("你好世界", repoUtf16.list().single().messages[0].content)
    }

    @Test
    fun streamJsonArrayElementsSplitsNestedObjectsAndLegacyFormatsStillWork() {
        val elements = mutableListOf<String>()
        val ok = ChatImporter.streamJsonArrayElements(
            StringReader("""[ {"a":"hello \"}\" world","b":[1,2]}, null, {"c":{"d":true}} ]"""),
        ) { elements.add(it) }
        assertTrue(ok)
        assertEquals(3, elements.size)
        assertEquals("""{"a":"hello \"}\" world","b":[1,2]}""", elements[0])
        assertEquals("null", elements[1])
        assertEquals("""{"c":{"d":true}}""", elements[2])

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

        val badJson = ChatImporter.importJsonText("{not valid json", repo)
        assertEquals(0, badJson.sessions)
        assertEquals("JSON 解析失败", badJson.detail)
        assertNull(ChatImporter.parseTimestampMs(null))
        assertNotNull(ChatImporter.parseTimestampMs(kotlinx.serialization.json.JsonPrimitive("2026-05-01T10:00:00Z")))
    }
}
