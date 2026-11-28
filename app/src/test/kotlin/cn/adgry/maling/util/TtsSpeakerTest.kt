package cn.adgry.maling.util

import cn.adgry.maling.ui.components.stripMarkdownSnippet
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsSpeakerTest {

    @Test
    fun stripForSpeech_removesFencedCodeBlocksAndKeepsProse() {
        val md = """
            先看下面的示例代码：
            ```kotlin
            fun main() {
                println("hello world")
            }
            ```
            以及另一个代码块：
            ~~~bash
            echo "secret"
            ~~~
            总结完成。
        """.trimIndent()

        val cleaned = TtsSpeaker.stripForSpeech(md)
        assertTrue(cleaned.contains("先看下面的示例代码"))
        assertTrue(cleaned.contains("总结完成"))
        assertFalse(cleaned.contains("println"))
        assertFalse(cleaned.contains("echo"))
        assertFalse(cleaned.contains("```"))
        assertFalse(cleaned.contains("~~~"))
    }

    @Test
    fun stripForSpeech_removesLatexWhilePreservingCurrency() {
        val md = """
            质能方程为 ${'$'}E = mc^2${'$'}，积分公式如下：
            ${'$'}${'$'}
            \int_0^1 x^2 \, dx = \frac{1}{3}
            ${'$'}${'$'}
            另外支持 \(a^2 + b^2 = c^2\) 和 \[x = \frac{-b}{2a}\]。
            但是价格区间是 ${'$'}10 to ${'$'}20，或者 ${'$'}10到${'$'}20，折扣后 ${'$'}9.99。
        """.trimIndent()

        val cleaned = TtsSpeaker.stripForSpeech(md)
        assertFalse(cleaned.contains("mc^2"))
        assertFalse(cleaned.contains("\\int"))
        assertFalse(cleaned.contains("\\frac"))
        assertFalse(cleaned.contains("a^2 + b^2"))
        assertTrue(cleaned.contains("\$10 to \$20"))
        assertTrue(cleaned.contains("\$10到\$20"))
        assertTrue(cleaned.contains("\$9.99"))
    }

    @Test
    fun stripForSpeech_removesUrlsImagesAndCleansMarkdownLinks() {
        val md = """
            ![示意图](https://example.com/pic.png)
            请访问 [码灵文档](https://github.com/adgry/MaLingAgent) 或查看 https://example.org/docs?a=1&b=2 与 www.example.com。
        """.trimIndent()

        val cleaned = TtsSpeaker.stripForSpeech(md)
        assertTrue(cleaned.contains("码灵文档"))
        assertFalse(cleaned.contains("https://"))
        assertFalse(cleaned.contains("www.example.com"))
        assertFalse(cleaned.contains("示意图"))
    }

    @Test
    fun stripForSpeech_cleansTablesAndMarkdownPunctuation() {
        val md = """
            ## 核心要点
            > 引用一段 **重点** 与 _斜体_ 和 ~~旧内容~~，函数名 `open_session` 与 snake_case_var 保持完整。
            - [x] 第一项
            - 第二项

            | 名称 | 状态 |
            | --- | :---: |
            | 编译 | 通过 |
            | 测试 | 完成 |
        """.trimIndent()

        val cleaned = TtsSpeaker.stripForSpeech(md)
        assertFalse(cleaned.contains("##"))
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("~~"))
        assertFalse(cleaned.contains("|"))
        assertFalse(cleaned.contains("---"))
        assertFalse(cleaned.contains("[x]"))
        assertTrue(cleaned.contains("核心要点"))
        assertTrue(cleaned.contains("重点"))
        assertTrue(cleaned.contains("open_session"))
        assertTrue(cleaned.contains("snake_case_var"))
        assertTrue(cleaned.contains("编译，通过"))
        assertTrue(cleaned.contains("测试，完成"))
    }

    @Test
    fun stripForSpeech_returnsEmptyForBlankOrCodeOnly() {
        assertEquals("", TtsSpeaker.stripForSpeech("   \n\t "))
        assertEquals("", TtsSpeaker.stripForSpeech("```python\nprint(1)\n```"))
    }

    @Test
    fun chunkForSpeech_splitsLongTextAtSentenceBoundaries() {
        val sentence = "这是一段用于测试语音分片切分逻辑的中文句子。"
        val longText = buildString {
            repeat(20) { append(sentence) }
        }
        val chunks = TtsSpeaker.chunkForSpeech(longText, maxChunkLen = 120)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 120 })
        assertEquals(longText, chunks.joinToString(""))
    }

    @Test
    fun chatDraftBridge_enqueueAndConsumeSemantics() {
        ChatDraftBridge.consume()
        assertNull(ChatDraftBridge.pending.value)

        val payload = ChatDraftPayload(
            text = "请分析这份报告",
            fileRelPaths = listOf("docs/report.md"),
            externalUris = listOf("content://example/1"),
            autoSend = true,
        )
        ChatDraftBridge.enqueue(payload)
        assertEquals(payload, ChatDraftBridge.pending.value)

        val consumed = ChatDraftBridge.consume()
        assertNotNull(consumed)
        assertEquals("请分析这份报告", consumed?.text)
        assertEquals(listOf("docs/report.md"), consumed?.fileRelPaths)
        assertEquals(listOf("content://example/1"), consumed?.externalUris)
        assertEquals(true, consumed?.autoSend)

        // Second consume returns null and state flow is cleared
        assertNull(ChatDraftBridge.pending.value)
        assertNull(ChatDraftBridge.consume())
    }

    @Test
    fun chatDraftBridge_supportsOpenCameraShortcutPayload() {
        ChatDraftBridge.consume()
        val cameraPayload = ChatDraftPayload(openCamera = true)
        ChatDraftBridge.enqueue(cameraPayload)
        val consumed = ChatDraftBridge.consume()
        assertNotNull(consumed)
        assertTrue(consumed!!.openCamera)
        assertEquals("", consumed.text)
    }

    @Test
    fun stripMarkdownSnippet_preservesSnakeCaseAndStripsLoneHashesAndItalics() {
        assertEquals("live_demo.html", stripMarkdownSnippet("## `live_demo.html`"))
        assertEquals(
            "已保存 wave3_qa_status 与 live_demo.html",
            stripMarkdownSnippet("> **已保存** `wave3_qa_status` 与 live_demo.html"),
        )
        assertEquals("italic and bold", stripMarkdownSnippet("_italic_ and __bold__"))
        assertEquals("foo_bar", stripMarkdownSnippet("_foo_bar_"))
        assertEquals("", stripMarkdownSnippet("#"))
        assertEquals("", stripMarkdownSnippet("###"))
        assertEquals("标题", stripMarkdownSnippet("#\n## 标题"))
    }

    private class FakeTtsEngine(
        private val speakHandler: (text: String, queueMode: Int, utteranceId: String) -> Int = { _, _, _ -> TtsSpeaker.TTS_SUCCESS },
    ) : TtsEngine {
        val spoken = mutableListOf<Triple<String, Int, String>>()
        var stopCount = 0
        var shutdownCount = 0
        var onDoneCb: ((String?) -> Unit)? = null
        var onErrorCb: ((String?) -> Unit)? = null
        var onStopCb: ((String?, Boolean) -> Unit)? = null

        override fun setLanguage(locale: Locale): Int = TtsSpeaker.TTS_SUCCESS

        override fun setSpeechRate(rate: Float): Int = TtsSpeaker.TTS_SUCCESS

        override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
            spoken += Triple(text, queueMode, utteranceId)
            return speakHandler(text, queueMode, utteranceId)
        }

        override fun stop(): Int {
            stopCount++
            return TtsSpeaker.TTS_SUCCESS
        }

        override fun shutdown() {
            shutdownCount++
        }

        override fun setListener(
            onDone: (String?) -> Unit,
            onError: (String?) -> Unit,
            onStop: (String?, Boolean) -> Unit,
        ) {
            onDoneCb = onDone
            onErrorCb = onError
            onStopCb = onStop
        }
    }

    @Test
    fun ttsSpeaker_speakErrorResetsStateAndReportsError() {
        val engine = FakeTtsEngine { _, _, _ -> TtsSpeaker.TTS_ERROR }
        val errors = mutableListOf<String>()
        val speaker = TtsSpeaker(
            engineFactory = { onInit ->
                onInit(TtsSpeaker.TTS_SUCCESS)
                engine
            },
            onError = { errors += it },
        )

        val started = speaker.speak("m1", "你好，这是语音朗读测试。")
        assertFalse(started)
        assertNull(speaker.speakingMsgId.value)
        assertEquals(listOf(TtsSpeaker.ERR_SPEAK_FAILED), errors)
        assertEquals(1, engine.stopCount)

        // Subsequent speak when already initialized also catches ERROR synchronously
        val startedAgain = speaker.speak("m2", "第二次朗读测试。")
        assertFalse(startedAgain)
        assertNull(speaker.speakingMsgId.value)
        assertEquals(2, errors.size)
    }

    @Test
    fun ttsSpeaker_secondChunkErrorStopsPlaybackAndClearsState() {
        var callIdx = 0
        val engine = FakeTtsEngine { _, _, _ ->
            callIdx++
            if (callIdx == 1) TtsSpeaker.TTS_SUCCESS else TtsSpeaker.TTS_ERROR
        }
        val errors = mutableListOf<String>()
        val speaker = TtsSpeaker(
            engineFactory = { onInit ->
                onInit(TtsSpeaker.TTS_SUCCESS)
                engine
            },
            onError = { errors += it },
        )

        val longText = "这是一句用于验证多段分片朗读中途失败自动重置状态的测试文本。".repeat(250)
        val started = speaker.speak("long1", longText)
        assertFalse(started)
        assertNull(speaker.speakingMsgId.value)
        assertEquals(2, engine.spoken.size)
        assertEquals(1, engine.stopCount)
        assertEquals(listOf(TtsSpeaker.ERR_SPEAK_FAILED), errors)
    }

    @Test
    fun ttsSpeaker_initFailureShutsDownEngineAndAllowsRetry() {
        val engines = mutableListOf<FakeTtsEngine>()
        val errors = mutableListOf<String>()
        var attempt = 0
        val speaker = TtsSpeaker(
            engineFactory = { onInit ->
                attempt++
                val eng = FakeTtsEngine()
                engines += eng
                onInit(if (attempt == 1) TtsSpeaker.TTS_ERROR else TtsSpeaker.TTS_SUCCESS)
                eng
            },
            onError = { errors += it },
        )

        // First attempt fails init -> failed engine must be shut down and state cleared
        assertFalse(speaker.speak("m1", "你好"))
        assertNull(speaker.speakingMsgId.value)
        assertEquals(1, engines[0].shutdownCount)
        assertEquals(listOf(TtsSpeaker.ERR_INIT_FAILED), errors)

        // Retry creates a fresh engine and succeeds
        assertTrue(speaker.speak("m2", "你好"))
        assertEquals("m2", speaker.speakingMsgId.value)
        assertEquals(2, engines.size)
        assertEquals(0, engines[1].shutdownCount)
        assertEquals(1, engines[1].spoken.size)
    }

    @Test
    fun ttsSpeaker_asyncInitFailureShutsDownAndClearsState() {
        var initCallback: ((Int) -> Unit)? = null
        val engine = FakeTtsEngine()
        val errors = mutableListOf<String>()
        val speaker = TtsSpeaker(
            engineFactory = { onInit ->
                initCallback = onInit
                engine
            },
            onError = { errors += it },
        )

        assertTrue(speaker.speak("m1", "异步初始化测试"))
        assertEquals("m1", speaker.speakingMsgId.value)

        initCallback!!.invoke(TtsSpeaker.TTS_ERROR)
        assertNull(speaker.speakingMsgId.value)
        assertEquals(1, engine.shutdownCount)
        assertEquals(listOf(TtsSpeaker.ERR_INIT_FAILED), errors)
    }

    @Test
    fun ttsSpeaker_stopAndDoneLifecycleClearsSpeakingState() {
        val engine = FakeTtsEngine()
        val errors = mutableListOf<String>()
        val speaker = TtsSpeaker(
            engineFactory = { onInit ->
                onInit(TtsSpeaker.TTS_SUCCESS)
                engine
            },
            onError = { errors += it },
        )

        assertTrue(speaker.speak("m1", "测试正常朗读与停止"))
        assertEquals("m1", speaker.speakingMsgId.value)

        speaker.stop()
        assertNull(speaker.speakingMsgId.value)
        assertEquals(1, engine.stopCount)

        // Final utterance onDone clears speakingMsgId
        assertTrue(speaker.speak("m2", "第二条朗读内容"))
        assertEquals("m2", speaker.speakingMsgId.value)
        engine.onDoneCb?.invoke("m2_0")
        assertNull(speaker.speakingMsgId.value)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun ttsSpeaker_shutdownBeforeAsyncInitShutsDownLateEngine() {
        var initCallback: ((Int) -> Unit)? = null
        val engine = FakeTtsEngine()
        val errors = mutableListOf<String>()
        val speaker = TtsSpeaker(
            engineFactory = { onInit ->
                initCallback = onInit
                engine
            },
            onError = { errors += it },
        )

        assertTrue(speaker.speak("m1", "页面关闭前开始初始化"))
        speaker.shutdown()
        assertNull(speaker.speakingMsgId.value)

        // Late onInit arriving after shutdown must not start speaking or leak
        initCallback!!.invoke(TtsSpeaker.TTS_SUCCESS)
        assertNull(speaker.speakingMsgId.value)
        assertTrue(engine.spoken.isEmpty())
        assertTrue(engine.shutdownCount >= 1)
        assertTrue(errors.isEmpty())
    }
}
