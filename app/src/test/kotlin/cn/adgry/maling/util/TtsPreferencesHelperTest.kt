package cn.adgry.maling.util

import cn.adgry.maling.data.Message
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPreferencesHelperTest {

    @Test
    fun shouldAutoReadSuppressesStoppedOrFailedPartialReplies() {
        val partialReply = Message(
            id = "m-partial",
            role = "assistant",
            content = "这是一段刚刚生成一半被用户点击停止或断网中断的正文内容",
        )

        // When hasRunFailure = true (Stop tapped or mid-stream failure), MUST NOT auto-read partial prose
        assertFalse(
            TtsPreferencesHelper.shouldAutoRead(
                autoReadEnabled = true,
                isScreenResumed = true,
                isRunning = false,
                sessionId = "s-1",
                latestAssistant = partialReply,
                lastAutoReadMsgId = "m-prev",
                hasRunFailure = true,
            ),
        )

        // When hasRunFailure = false (clean completion), auto-read is allowed
        assertTrue(
            TtsPreferencesHelper.shouldAutoRead(
                autoReadEnabled = true,
                isScreenResumed = true,
                isRunning = false,
                sessionId = "s-1",
                latestAssistant = partialReply,
                lastAutoReadMsgId = "m-prev",
                hasRunFailure = false,
            ),
        )
    }

    @Test
    fun isLikelyErrorMessageAndShouldAutoReadBlockEmptyModelFallbackPlaceholders() {
        val fullWidthPlaceholder = "（模型未返回正文）"
        val fullWidthWithHint = "（模型未返回正文，请检查模型配置或重试）"
        val asciiPlaceholder = "(模型未返回正文)"

        assertTrue(TtsPreferencesHelper.isLikelyErrorMessage(fullWidthPlaceholder))
        assertTrue(TtsPreferencesHelper.isLikelyErrorMessage(fullWidthWithHint))
        assertTrue(TtsPreferencesHelper.isLikelyErrorMessage(asciiPlaceholder))
        assertFalse(TtsPreferencesHelper.isLikelyErrorMessage("正常回复内容：模型已成功生成结果。"))

        for ((idx, text) in listOf(fullWidthPlaceholder, fullWidthWithHint, asciiPlaceholder).withIndex()) {
            val msg = Message(id = "m-empty-$idx", role = "assistant", content = text)
            assertFalse(
                "Expected placeholder '$text' to be skipped by shouldAutoRead",
                TtsPreferencesHelper.shouldAutoRead(
                    autoReadEnabled = true,
                    isScreenResumed = true,
                    isRunning = false,
                    sessionId = "s-1",
                    latestAssistant = msg,
                    lastAutoReadMsgId = null,
                    hasRunFailure = false,
                ),
            )
        }
    }
}
