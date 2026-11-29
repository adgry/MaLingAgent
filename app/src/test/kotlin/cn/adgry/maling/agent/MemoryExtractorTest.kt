package cn.adgry.maling.agent

import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 32 Track 2 单元测试（`MemoryExtractor`）：
 * 1. 解析裸 JSON 数组、```` ```json ```` 围栏块及 `{"memories":[...]}` 包装对象；
 * 2. 与已有记忆键碰撞标记 `isUpdate` / `existingValue`、非法键名清洗、去重与 8 条上限；
 * 3. 畸形/非 JSON 输出优雅降级返回空列表不抛异常；
 * 4. 离线兜底规则从显式偏好/指令/项目事实提取候选并识别已有键更新；
 * 5. 对话摘录过滤 tool/system/空消息并在上限内优先保留最新对话且维持正序。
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

        // 大小写不敏感命中已有键，复用原规范键名并标记 isUpdate + existingValue
        val first = parsed[0]
        assertEquals("Project_Stack", first.key)
        assertTrue(first.isUpdate)
        assertEquals("Kotlin + Compose", first.existingValue)

        // 含 ../ 与非法字符的键名被清洗为合法 MemoryRepo 键且命中已有 user_style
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
            Message(id = "u1", role = "user", content = "请记住：提交代码前先跑静态语法和导入检查\n以后回答请尽量分点并附上文件路径\n技术栈：Kotlin + Jetpack Compose + OkHttp"),
            Message(id = "a1", role = "assistant", content = "好的，已了解您的要求。"),
        )
        val existing = mapOf("project_info" to "技术栈：Kotlin")
        val extracted = MemoryExtractor.extractOfflineFallback(messages, existingKeys = existing)

        assertEquals(3, extracted.size)
        assertTrue(extracted.any { it.value.contains("静态语法") && it.category == "偏好" })
        assertTrue(extracted.any { it.key == "user_preference" && it.value.contains("文件路径") })
        val proj = extracted.first { it.key == "project_info" }
        assertTrue(proj.isUpdate)
        assertEquals("技术栈：Kotlin", proj.existingValue)
        assertTrue(proj.value.contains("OkHttp"))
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
}
