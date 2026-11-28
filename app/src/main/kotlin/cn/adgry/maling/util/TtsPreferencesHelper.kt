package cn.adgry.maling.util

import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Wave 8A pure-JVM helpers for persisted TTS speech rate presets & smart hands-free auto-read gating.
 */
object TtsPreferencesHelper {

    const val MIN_RATE: Float = 0.5f
    const val MAX_RATE: Float = 2.0f
    const val DEFAULT_RATE: Float = 1.0f

    val RATE_PRESETS: List<Float> = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)

    /** Clamps [rate] safely into `[0.5f, 2.0f]`, falling back to `1.0f` for `NaN`/`Infinity`. */
    fun clampRate(rate: Float): Float {
        if (!rate.isFinite()) return DEFAULT_RATE
        return rate.coerceIn(MIN_RATE, MAX_RATE)
    }

    /** Advances to the next speed preset in [RATE_PRESETS], wrapping from `2.0f` back to `0.8f`. */
    fun nextRate(currentRate: Float): Float {
        val safe = clampRate(currentRate)
        return RATE_PRESETS.firstOrNull { it > safe + 0.01f } ?: RATE_PRESETS.first()
    }

    /** Formats a speech rate crisply (`0.8x`, `1.0x`, `1.25x`, `1.5x`, `2.0x`). */
    fun formatRate(rate: Float): String {
        val safe = clampRate(rate)
        val hundredths = (safe * 100f).roundToInt()
        return if (hundredths % 10 == 0) {
            String.format(Locale.US, "%.1fx", hundredths / 100.0)
        } else {
            String.format(Locale.US, "%.2fx", hundredths / 100.0)
        }
    }

    /**
     * Returns the latest assistant message ID in [session] so UI can seed `lastAutoReadMsgId`
     * when opening/switching sessions and never auto-read historical messages.
     */
    fun initialLastAutoReadId(session: ChatSession?): String? =
        session?.messages?.lastOrNull { it.role == "assistant" }?.id

    /**
     * Determines whether [latestAssistant] should be spoken automatically when a turn completes.
     *
     * Blocks:
     * - disabled setting, non-resumed screen, active streaming run, run failure/stop, or missing session
     * - non-assistant messages, pending tool approval turns, or already-read message IDs
     * - blank, code/image-only (no speakable prose), tool-only, empty-reply, or local error messages
     */
    fun shouldAutoRead(
        autoReadEnabled: Boolean,
        isScreenResumed: Boolean,
        isRunning: Boolean,
        sessionId: String?,
        latestAssistant: Message?,
        lastAutoReadMsgId: String?,
        hasRunFailure: Boolean = false,
    ): Boolean {
        if (!autoReadEnabled || !isScreenResumed || isRunning || hasRunFailure) return false
        if (sessionId.isNullOrBlank()) return false
        val msg = latestAssistant ?: return false
        if (msg.role != "assistant") return false
        if (msg.id.isBlank() || msg.id == lastAutoReadMsgId) return false
        if (msg.pendingApproval != null) return false

        val raw = msg.content.trim()
        if (raw.isEmpty()) return false
        if (isLikelyErrorMessage(raw)) return false

        val speakable = TtsSpeaker.stripForSpeech(raw).trim()
        if (speakable.isEmpty()) return false
        if (msg.toolCalls.isNotEmpty() && speakable.length < 4) return false

        return true
    }

    /** Heuristic filter preventing TTS from reading local error/abort/empty status placeholders aloud. */
    fun isLikelyErrorMessage(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        return trimmed.startsWith("错误：") ||
            trimmed.startsWith("错误:") ||
            trimmed.startsWith("❌") ||
            trimmed.startsWith("[错误]") ||
            trimmed.startsWith("Error:", ignoreCase = true) ||
            trimmed.startsWith("请求失败") ||
            trimmed.startsWith("网络错误") ||
            trimmed.startsWith("生成失败") ||
            trimmed.startsWith("已停止生成") ||
            trimmed.startsWith("（模型未返回正文") ||
            trimmed.startsWith("(模型未返回正文")
    }
}
