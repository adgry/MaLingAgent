package cn.adgry.maling.agent

import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.Message
import cn.adgry.maling.disambiguateMemoryKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 32 / Wave 33 Track 2 单元测试（`MemoryExtractor` + 批内键名消歧）：
 * 1. 解析裸 JSON 数组、多行 ```` ```json ```` 围栏块及 `{"memories":[...]}` 包装对象；
 * 2. 与已有记忆键碰撞标记 `isUpdate` / `existingValue`、非法键名清洗、去重与 8 条上限；
 * 3. 畸形/非 JSON 输出优雅降级返回空列表不抛异常；
 * 4. 离线兜底规则从显式偏好/指令/项目事实提取候选；
 * 5. 对话摘录过滤 tool/system/空消息并在上限内优先保留最新对话且维持正序；
 * 6. 单对象 JSON + 带 `[用户]` 括号的前导自然语言 + 单行围栏代码块解析；
 * 7. 离线兜底跳过已有 `user_note_1` 与重复内容，并保留多条 `user_preference_N` / `project_info_N`；
 * 8. `parseCandidatesJsonStrict` 与 `evaluateExtractStreamResult` 严格区分合法 `[]` 与不可解析/截断失败，以及批内键名 `_2`/`_3` 消歧。
 */
class MemoryExtractorTest {

    @Test
    fun parseCandidatesJson_handlesRawArrayFencedJsonAndWrappedObject() {
        val rawArray = """
            [
              {"key": "code_style", "value": "始终使用 Kotlin 协程与不可变数据类", "category": "技术"},
              {"key": "reply_lang", "value": "默认使用简洁中文回答", "category": "偏好"}
            ]
        """.trimIndent()
        val parsedRaw = MemoryExtractor.parseCandidatesJson(rawArray)
        assertEquals(2, parsedRaw.size)
        assertEquals("code_style", parsedRaw[0].key)
        assertEquals("技术", parsedRaw[0].category)
        assertFalse(parsedRaw[0].isUpdate)
        assertNull(parsedRaw[0].existingValue)

        val fenced = """
            下面是提取结果：
            ```json
            [
              {"key": "deploy_target", "value": "Android 16 ARM64 (HarmonyOS 7.0)", "category": "项目"}
            ]
            ```
        """.trimIndent()
        val parsedFenced = MemoryExtractor.parseCandidatesJson(fenced)
        assertEquals(1, parsedFenced.size)
        assertEquals("deploy_target", parsedFenced.single().key)
        assertEquals("项目", parsedFenced.single().category)

        val wrappedObj = """
            {
              "memories": [
                {"name": "ui_palette", "content": "采用温暖羊皮纸与赤陶主色体系", "tag": "约束"}
              ]
            }
        """.trimIndent()
        val parsedWrapped = MemoryExtractor.parseCandidatesJson(wrappedObj)
        assertEquals(1, parsedWrapped.size)
        assertEquals("ui_palette", parsedWrapped.single().key)
        assertEquals("采用温暖羊皮纸与赤陶主色体系", parsedWrapped.single().value)
        assertEquals("约束", parsedWrapped.single().category)
    }

    @Test
    fun parseCandidatesJson_detectsExistingKeyCollisionsSanitizesKeysAndDeduplicates() {
        val existing = mapOf(
            "Project_Stack" to "Kotlin + Compose",
            "user_style" to "旧偏好",
        )
        val raw = """
            [
              {"key": "project_stack", "value": "Kotlin + Compose + Material 3", "category": "项目"},
              {"key": "../user/style..?", "value": "新偏好：输出直接给结论", "category": "偏好"},
              {"key": "PROJECT_STACK", "value": "重复项应被去重", "category": "项目"},
              {"key": "k3", "value": "v3"},
              {"key": "k4", "value": "v4"},
              {"key": "k5", "value": "v5"},
              {"key": "k6", "value": "v6"},
              {"key": "k7", "value": "v7"},
              {"key": "k8", "value": "v8"},
              {"key": "k9", "value": "v9"},
              {"key": "k10", "value": "超出 8 条上限应截断"}
            ]
        """.trimIndent()

        val parsed = MemoryExtractor.parseCandidatesJson(raw, existingKeys = existing)
        assertEquals(MemoryExtractor.MAX_CANDIDATES, parsed.size)

        val first = parsed[0]
        assertEquals("Project_Stack", first.key)
        assertTrue(first.isUpdate)
        assertEquals("Kotlin + Compose", first.existingValue)

        val second = parsed[1]
        assertTrue("清洗后键名必须通过 MemoryRepo.validateKey", MemoryRepo.validateKey(second.key).isSuccess)
        assertEquals("user_style", second.key)
        assertTrue(second.isUpdate)
        assertEquals("旧偏好", second.existingValue)
    }

    @Test
    fun parseCandidatesJson_returnsEmptyGracefullyOnMalformedOrNonJsonOutput() {
        assertTrue(MemoryExtractor.parseCandidatesJson("").isEmpty())
        assertTrue(MemoryExtractor.parseCandidatesJson("抱歉，本轮对话没有需要记住的信息。").isEmpty())
        assertTrue(MemoryExtractor.parseCandidatesJson("[{\"key\": \"broken\", ").isEmpty())
        assertTrue(MemoryExtractor.parseCandidatesJson("{\"unexpected\": 123}").isEmpty())
    }

    @Test
    fun extractOfflineFallback_extractsExplicitUserPreferencesAndProjectFacts() {
        val messages = listOf(
            Message(
                id = "u1",
                role = "user",
                content = "请记住：提交代码前先跑静态语法和导入检查\n以后回答请尽量分点并附上文件路径\n技术栈：Kotlin + Jetpack Compose + OkHttp",
            ),
            Message(id = "a1", role = "assistant", content = "好的，已了解您的要求。"),
        )
        val extracted = MemoryExtractor.extractOfflineFallback(messages)

        assertEquals(3, extracted.size)
        assertEquals("user_note_1", extracted[0].key)
        assertTrue(extracted[0].value.contains("静态语法") && extracted[0].category == "偏好")
        assertEquals("user_preference_1", extracted[1].key)
        assertTrue(extracted[1].value.contains("文件路径"))
        assertEquals("project_info_1", extracted[2].key)
        assertTrue(extracted[2].value.contains("OkHttp") && extracted[2].category == "项目")
    }

    @Test
    fun buildTranscript_capsLengthAndFiltersToolOrBlankMessages() {
        val messages = listOf(
            Message(id = "s1", role = "system", content = "system prompt should be skipped"),
            Message(id = "u1", role = "user", content = "旧问题：" + "A".repeat(300)),
            Message(id = "t1", role = "tool", content = "", toolResult = "huge tool output should be skipped"),
            Message(id = "a1", role = "assistant", content = "   "),
            Message(id = "u2", role = "user", content = "新问题：请帮我设计记忆提取器"),
            Message(id = "a2", role = "assistant", content = "新回复：已完成设计并支持离线兜底"),
        )

        val transcript = MemoryExtractor.buildTranscript(messages, maxChars = 160)
        assertTrue("摘录长度 ${transcript.length} 必须 <= 160", transcript.length <= 160)
        assertFalse(transcript.contains("system prompt"))
        assertFalse(transcript.contains("huge tool output"))
        assertFalse("超限时应舍弃最旧的 300 字消息", transcript.contains("旧问题"))
        assertTrue(transcript.contains("[用户] 新问题：请帮我设计记忆提取器"))
        assertTrue(transcript.contains("[助手] 新回复：已完成设计并支持离线兜底"))
        assertTrue(
            "保留的消息必须保持时间正序",
            transcript.indexOf("新问题") < transcript.indexOf("新回复"),
        )
    }

    @Test
    fun parseCandidatesJson_handlesSingleObjectBracketedPreambleAndSingleLineFence() {
        // 1. 裸单对象 JSON（无外层 []）
        val singleObj = """{"key": "default_branch", "value": "feat/v1.3-evolution", "category": "项目"}"""
        val parsedSingle = MemoryExtractor.parseCandidatesJsonStrict(singleObj)
        assertTrue(parsedSingle.isSuccess)
        assertEquals(1, parsedSingle.getOrNull()?.size)
        assertEquals("default_branch", parsedSingle.getOrNull()?.single()?.key)

        // 2. 前导自然语言包含 [用户] 括号，扫描后续 `[` 起点仍能正确提取数组
        val bracketedPreamble = "从[用户]与[助手]对话中提取到以下长期记忆：\n[{\"key\":\"build_env\",\"value\":\"Android 16 ARM64\",\"category\":\"技术\"}]"
        val parsedPreamble = MemoryExtractor.parseCandidatesJsonStrict(bracketedPreamble)
        assertTrue(parsedPreamble.isSuccess)
        assertEquals(1, parsedPreamble.getOrNull()?.size)
        assertEquals("build_env", parsedPreamble.getOrNull()?.single()?.key)

        // 3. 单行 ```json [...]``` 围栏代码块
        val singleLineFence = """```json [{"key": "theme_pref", "value": "暗色深炭主题", "category": "偏好"}]```"""
        val parsedFence = MemoryExtractor.parseCandidatesJsonStrict(singleLineFence)
        assertTrue(parsedFence.isSuccess)
        assertEquals("theme_pref", parsedFence.getOrNull()?.single()?.key)
    }

    @Test
    fun extractOfflineFallback_skipsExistingUserNoteAndPreservesMultiplePrefsAndProjectFacts() {
        val existing = mapOf(
            "USER_NOTE_1" to "已有旧笔记",
            "project_info_1" to "项目路径：/existing/app",
        )
        val messages = listOf(
            Message(
                id = "u1",
                role = "user",
                content = listOf(
                    "请记住：优先使用不可变数据结构",
                    "我喜欢深色主题",
                    "默认使用中文注释",
                    "项目路径：/existing/app",
                    "项目路径：/new/workspace",
                    "技术栈：Kotlin + Compose + Material 3",
                ).joinToString("\n"),
            ),
        )
        val extracted = MemoryExtractor.extractOfflineFallback(messages, existingKeys = existing)
        val keys = extracted.map { it.key }

        // 跳过已有 USER_NOTE_1，避免覆盖不相关的旧笔记
        assertTrue("应跳过已有 user_note_1 并分配 user_note_2，实际 $keys", "user_note_2" in keys)
        assertFalse("user_note_1" in keys)
        // 多条偏好全部保留（user_preference_1, user_preference_2）
        assertTrue("user_preference_1" in keys && "user_preference_2" in keys)
        // 跳过完全相同内容 "项目路径：/existing/app"，保留两条新项目事实（project_info_2, project_info_3）
        assertTrue("project_info_2" in keys && "project_info_3" in keys)
        assertEquals(5, extracted.size)
        assertTrue(extracted.none { it.value == "项目路径：/existing/app" })
    }

    @Test
    fun parseCandidatesJsonStrict_distinguishesEmptyJsonFromNonJsonAndDisambiguatesBatchKeys() {
        // 合法空数组与空包装对象均视为成功空结果
        val emptyArr = MemoryExtractor.parseCandidatesJsonStrict("[]")
        assertTrue(emptyArr.isSuccess)
        assertTrue(emptyArr.getOrNull()!!.isEmpty())

        val emptyWrapped = MemoryExtractor.parseCandidatesJsonStrict("""{"memories": []}""")
        assertTrue(emptyWrapped.isSuccess)
        assertTrue(emptyWrapped.getOrNull()!!.isEmpty())

        // 完全非 JSON 文本与被长度截断的半截 JSON 必须返回失败，避免误报「未发现新记忆」
        assertTrue(MemoryExtractor.parseCandidatesJsonStrict("今天天气不错，没有 JSON").isFailure)
        val truncated = MemoryExtractor.evaluateExtractStreamResult(
            rawOutput = "[{\"key\":\"partial\",\"value\":\"被截断",
            finishReason = "length",
            streamError = null,
        )
        assertTrue(truncated.isFailure)
        assertTrue(truncated.exceptionOrNull()?.message.orEmpty().contains("截断"))

        // 批内清洗后冲突键（大小写不敏感）自动追加 _2 / _3 消歧，不静默覆写
        val resolved = disambiguateMemoryKeys(
            listOf(
                MemoryCandidate(key = "user style", value = "偏好一"),
                MemoryCandidate(key = "user_style", value = "偏好二"),
                MemoryCandidate(key = "USER_STYLE", value = "偏好三"),
            ),
        )
        assertEquals(
            listOf("user_style" to "偏好一", "user_style_2" to "偏好二", "USER_STYLE_3" to "偏好三"),
            resolved,
        )
    }
}
