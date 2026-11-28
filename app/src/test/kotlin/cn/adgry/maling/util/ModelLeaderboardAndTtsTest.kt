package cn.adgry.maling.util

import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.PendingApproval
import cn.adgry.maling.data.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLeaderboardAndTtsTest {

    // ============ ModelLeaderboardAnalyzer ============

    @Test
    fun analyzesTtftAvgAndP50WeightedSpeedCacheHitAndCostCorrectly() {
        val now = 1_760_000_000_000L
        val session = ChatSession(
            id = "s-metrics",
            title = "基准测试",
            modelId = "deepseek-v4-1-flash-1017",
            updatedAt = now,
            messages = listOf(
                Message(id = "u1", role = "user", content = "hi", timestamp = now - 5_000L),
                // Request 1: TTFT 400ms, 100 out tok in 2000ms (50 tok/s), 500/1000 cached
                Message(
                    id = "a1",
                    role = "assistant",
                    model = "deepseek-v4-1-flash-1017",
                    inputTokens = 1000,
                    cachedTokens = 500,
                    outputTokens = 100,
                    firstTokenMs = 400,
                    totalMs = 2000,
                    timestamp = now - 4_000L,
                ),
                // Request 2: TTFT 600ms, 300 out tok in 3000ms (100 tok/s), 1500/2000 cached
                Message(
                    id = "a2",
                    role = "assistant",
                    model = "deepseek-v4-1-flash-1017",
                    inputTokens = 2000,
                    cachedTokens = 1500,
                    outputTokens = 300,
                    firstTokenMs = 600,
                    totalMs = 3000,
                    timestamp = now - 3_000L,
                ),
                // Request 3: TTFT 2000ms, invalid totalMs=0 (excluded from speed denominator!)
                Message(
                    id = "a3",
                    role = "assistant",
                    model = "deepseek-v4-1-flash-1017",
                    inputTokens = 1000,
                    cachedTokens = 1500, // malformed > input -> must clamp to 1000
                    outputTokens = 200,
                    firstTokenMs = 2000,
                    totalMs = 0,
                    timestamp = now - 2_000L,
                ),
                // Request 4: TTFT 1000ms, 600 out tok in 5000ms (120 tok/s)
                Message(
                    id = "a4",
                    role = "assistant",
                    model = "deepseek-v4-1-flash-1017",
                    inputTokens = 1000,
                    cachedTokens = 0,
                    outputTokens = 600,
                    firstTokenMs = 1000,
                    totalMs = 5000,
                    timestamp = now - 1_000L,
                ),
            ),
        )

        val report = ModelLeaderboardAnalyzer.analyze(listOf(session), periodDays = -1, nowMs = now)
        assertEquals(1, report.models.size)
        val stat = report.models.first()
        assertEquals("deepseek-v4-1-flash-1017", stat.model)
        assertEquals(4, stat.requests)
        assertEquals(5000L, stat.inputTokens)
        assertEquals(1200L, stat.outputTokens)
        assertEquals(3000L, stat.cachedTokens) // 500 + 1500 + clamped(1000) + 0
        assertEquals(60, stat.cacheHitPct)

        // TTFT samples: [400, 600, 1000, 2000] -> avg = 1000ms, even median p50 = (600+1000)/2 = 800ms
        assertEquals(1000L, stat.avgTtftMs)
        assertEquals(800L, stat.p50TtftMs)
        assertEquals(4, stat.ttftSampleCount)

        // Weighted tok/s (a1+a2+a4 only, skipping a3 with totalMs=0): (100+300+600)=1000 tok / 10s = 100.0 tok/s
        assertEquals(100.0, stat.avgTokPerSec, 0.01)
        assertEquals(3, stat.speedSampleCount)

        val expectedCost = ModelPricing.estimateCostUsd("deepseek-v4-1-flash-1017", 5000L, 3000L, 1200L)
        assertEquals(expectedCost, stat.estimatedCostUsd, 1e-9)

        // Single model => no multi-model winner badges
        assertNull(report.fastestTtftModel)
        assertNull(report.highestSpeedModel)
        assertNull(report.bestCacheModel)
    }

    @Test
    fun periodCutoffFiltersOldMessagesAndFallsBackToSessionUpdatedAt() {
        val dayMs = 86_400_000L
        val now = 1_760_000_000_000L

        val recent = ChatSession(
            id = "s-recent",
            updatedAt = now - 2 * dayMs,
            messages = listOf(
                // timestamp=0 falls back to session.updatedAt (2 days ago -> inside 7d, outside 1d)
                Message(id = "r1", role = "assistant", model = "gpt-6-luna", inputTokens = 500, outputTokens = 100, timestamp = 0L),
                // 3 hours ago -> inside 1d
                Message(id = "r2", role = "assistant", model = "deepseek-v4", inputTokens = 400, outputTokens = 80, timestamp = now - 3 * 3_600_000L),
            ),
        )
        val old = ChatSession(
            id = "s-old",
            updatedAt = now - 40 * dayMs,
            messages = listOf(
                Message(id = "o1", role = "assistant", model = "claude-sonnet-4", inputTokens = 2000, outputTokens = 500, timestamp = now - 40 * dayMs),
            ),
        )

        val day1 = ModelLeaderboardAnalyzer.analyze(listOf(recent, old), periodDays = 1, nowMs = now)
        assertEquals(listOf("deepseek-v4"), day1.models.map { it.model })

        val day7 = ModelLeaderboardAnalyzer.analyze(listOf(recent, old), periodDays = 7, nowMs = now)
        assertEquals(setOf("gpt-6-luna", "deepseek-v4"), day7.models.map { it.model }.toSet())

        val allTime = ModelLeaderboardAnalyzer.analyze(listOf(recent, old), periodDays = -1, nowMs = now)
        assertEquals(3, allTime.models.size)

        assertEquals(1, ModelLeaderboardAnalyzer.periodDaysForIndex(0))
        assertEquals(7, ModelLeaderboardAnalyzer.periodDaysForIndex(1))
        assertEquals(30, ModelLeaderboardAnalyzer.periodDaysForIndex(2))
        assertEquals(365, ModelLeaderboardAnalyzer.periodDaysForIndex(3))
        assertEquals(-1, ModelLeaderboardAnalyzer.periodDaysForIndex(4))
    }

    @Test
    fun allFiveSortModesAndMultiModelWinnerBadgesWorkAccurately() {
        val now = 1_760_000_000_000L
        val session = ChatSession(
            id = "s-multi",
            updatedAt = now,
            messages = listOf(
                // Model A (deepseek-v4): best cache (80%), highest token volume, cheap
                Message(
                    id = "a1", role = "assistant", model = "deepseek-v4-1-flash-1017",
                    inputTokens = 100_000, cachedTokens = 80_000, outputTokens = 10_000,
                    firstTokenMs = 900, totalMs = 200_000, timestamp = now, // 50 tok/s
                ),
                // Model B (gpt-6-luna): fastest TTFT (450ms), highest cost, medium speed (80 tok/s)
                Message(
                    id = "b1", role = "assistant", model = "gpt-6-luna",
                    inputTokens = 40_000, cachedTokens = 10_000, outputTokens = 8_000,
                    firstTokenMs = 450, totalMs = 100_000, timestamp = now, // 80 tok/s
                ),
                // Model C (gemini-2.5-flash): highest speed (120 tok/s), 0 cache, odd TTFT samples [500, 700, 1200] -> p50=700
                Message(
                    id = "c1", role = "assistant", model = "gemini-2.5-flash",
                    inputTokens = 10_000, cachedTokens = 0, outputTokens = 6_000,
                    firstTokenMs = 500, totalMs = 50_000, timestamp = now,
                ),
                Message(
                    id = "c2", role = "assistant", model = "gemini-2.5-flash",
                    inputTokens = 10_000, cachedTokens = 0, outputTokens = 6_000,
                    firstTokenMs = 1200, totalMs = 50_000, timestamp = now,
                ),
                Message(
                    id = "c3", role = "assistant", model = "gemini-2.5-flash",
                    inputTokens = 10_000, cachedTokens = 0, outputTokens = 6_000,
                    firstTokenMs = 700, totalMs = 50_000, timestamp = now,
                ),
                // Model D (custom-local): missing TTFT & speed timings -> must sort last in TTFT & SPEED
                Message(
                    id = "d1", role = "assistant", model = "custom-local",
                    inputTokens = 5_000, cachedTokens = 0, outputTokens = 500,
                    firstTokenMs = 0, totalMs = 0, timestamp = now,
                ),
            ),
        )

        val base = ModelLeaderboardAnalyzer.analyze(listOf(session), periodDays = -1, nowMs = now, sortBy = LeaderboardSort.USAGE)
        assertEquals("gpt-6-luna", base.fastestTtftModel)
        assertEquals("gemini-2.5-flash", base.highestSpeedModel)
        assertEquals("deepseek-v4-1-flash-1017", base.bestCacheModel)

        // USAGE: deepseek (110k) > gpt-6 (48k) = gemini (48k, 3 req > 1 req) > custom-local (5.5k)
        assertEquals("deepseek-v4-1-flash-1017", base.models.first().model)
        assertEquals("custom-local", base.models.last().model)

        // SPEED: gemini (120) > gpt-6 (80) > deepseek (50) > custom-local (0)
        val bySpeed = ModelLeaderboardAnalyzer.sortModels(base.models, LeaderboardSort.SPEED)
        assertEquals(
            listOf("gemini-2.5-flash", "gpt-6-luna", "deepseek-v4-1-flash-1017", "custom-local"),
            bySpeed.map { it.model },
        )

        // TTFT: gpt-6 (450ms) < gemini (p50=700ms) < deepseek (900ms) < custom-local (0ms -> last)
        val byTtft = ModelLeaderboardAnalyzer.sortModels(base.models, LeaderboardSort.TTFT)
        assertEquals(
            listOf("gpt-6-luna", "gemini-2.5-flash", "deepseek-v4-1-flash-1017", "custom-local"),
            byTtft.map { it.model },
        )

        // CACHE: deepseek (80%) > gpt-6 (25%) > gemini (0%) / custom-local (0%)
        val byCache = ModelLeaderboardAnalyzer.sortModels(base.models, LeaderboardSort.CACHE)
        assertEquals("deepseek-v4-1-flash-1017", byCache[0].model)
        assertEquals("gpt-6-luna", byCache[1].model)

        // COST: gpt-6 is priciest per token -> ranks #1
        val byCost = ModelLeaderboardAnalyzer.sortModels(base.models, LeaderboardSort.COST)
        assertEquals("gpt-6-luna", byCost.first().model)

        // Formatting helpers
        assertEquals("--", ModelLeaderboardAnalyzer.formatTtft(0L))
        assertEquals("85ms", ModelLeaderboardAnalyzer.formatTtft(85L))
        assertEquals("0.6s", ModelLeaderboardAnalyzer.formatTtft(600L))
        assertEquals("52 tok/s", ModelLeaderboardAnalyzer.formatSpeed(52.4))
        assertEquals("8.4 tok/s", ModelLeaderboardAnalyzer.formatSpeed(8.44))
        assertEquals("--", ModelLeaderboardAnalyzer.formatSpeed(Double.NaN))
        assertEquals("1.25M", ModelLeaderboardAnalyzer.formatCompactTokens(1_250_000L))
    }

    // ============ TtsPreferencesHelper ============

    @Test
    fun ttsRateClampingCyclingAndFormattingWorkCleanly() {
        assertEquals(listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f), TtsPreferencesHelper.RATE_PRESETS)

        assertEquals(0.5f, TtsPreferencesHelper.clampRate(0.1f), 0.001f)
        assertEquals(2.0f, TtsPreferencesHelper.clampRate(4.5f), 0.001f)
        assertEquals(1.0f, TtsPreferencesHelper.clampRate(Float.NaN), 0.001f)
        assertEquals(1.0f, TtsPreferencesHelper.clampRate(Float.POSITIVE_INFINITY), 0.001f)

        // Exact preset cycle with wrap-around
        assertEquals(1.0f, TtsPreferencesHelper.nextRate(0.8f), 0.001f)
        assertEquals(1.25f, TtsPreferencesHelper.nextRate(1.0f), 0.001f)
        assertEquals(1.5f, TtsPreferencesHelper.nextRate(1.25f), 0.001f)
        assertEquals(2.0f, TtsPreferencesHelper.nextRate(1.5f), 0.001f)
        assertEquals(0.8f, TtsPreferencesHelper.nextRate(2.0f), 0.001f)
        // Intermediate non-preset rate advances to next higher preset
        assertEquals(1.25f, TtsPreferencesHelper.nextRate(1.1f), 0.001f)

        assertEquals("0.8x", TtsPreferencesHelper.formatRate(0.8f))
        assertEquals("1.0x", TtsPreferencesHelper.formatRate(1.0f))
        assertEquals("1.25x", TtsPreferencesHelper.formatRate(1.25f))
        assertEquals("1.5x", TtsPreferencesHelper.formatRate(1.5f))
        assertEquals("2.0x", TtsPreferencesHelper.formatRate(2.0f))
    }

    @Test
    fun shouldAutoReadDeduplicatesAndSkipsInvalidToolErrorOrCodeOnlyReplies() {
        val goodReply = Message(id = "m-ok", role = "assistant", content = "已完成代码修复，所有单元测试全部通过。")
        val userMsg = Message(id = "m-user", role = "user", content = "你好")
        val blankReply = Message(id = "m-blank", role = "assistant", content = "   ")
        val codeOnlyReply = Message(id = "m-code", role = "assistant", content = "```kotlin\nfun main() = Unit\n```")
        val toolOnlyReply = Message(
            id = "m-tool",
            role = "assistant",
            content = "好",
            toolCalls = listOf(ToolCall(id = "tc1", name = "fs_read")),
        )
        val pendingApprovalReply = Message(
            id = "m-approve",
            role = "assistant",
            content = "请确认是否执行删除操作",
            pendingApproval = PendingApproval(ToolCall("tc2", "fs_delete"), "高危操作"),
        )
        val errorReply1 = Message(id = "m-err1", role = "assistant", content = "错误：HTTP 502 Bad Gateway")
        val errorReply2 = Message(id = "m-err2", role = "assistant", content = "❌ 请求超时，请稍后重试")
        val errorReply3 = Message(id = "m-err3", role = "assistant", content = "Error: connection reset")

        // Valid fresh completion triggers auto-read
        assertTrue(
            TtsPreferencesHelper.shouldAutoRead(
                autoReadEnabled = true,
                isScreenResumed = true,
                isRunning = false,
                sessionId = "s-1",
                latestAssistant = goodReply,
                lastAutoReadMsgId = "m-prev",
            ),
        )

        // Duplicate on recomposition / session reopen is blocked
        assertFalse(
            TtsPreferencesHelper.shouldAutoRead(
                autoReadEnabled = true,
                isScreenResumed = true,
                isRunning = false,
                sessionId = "s-1",
                latestAssistant = goodReply,
                lastAutoReadMsgId = "m-ok",
            ),
        )

        // Lifecycle / toggle / streaming gates
        assertFalse(TtsPreferencesHelper.shouldAutoRead(false, true, false, "s-1", goodReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, false, false, "s-1", goodReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, true, "s-1", goodReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, null, goodReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", null, null))

        // Invalid message categories are all skipped
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", userMsg, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", blankReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", codeOnlyReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", toolOnlyReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", pendingApprovalReply, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", errorReply1, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", errorReply2, null))
        assertFalse(TtsPreferencesHelper.shouldAutoRead(true, true, false, "s-1", errorReply3, null))

        // Session switch seeding helper returns last assistant id
        val sess = ChatSession(id = "s-1", messages = listOf(userMsg, goodReply))
        assertEquals("m-ok", TtsPreferencesHelper.initialLastAutoReadId(sess))
        assertNull(TtsPreferencesHelper.initialLastAutoReadId(null))
    }
}
