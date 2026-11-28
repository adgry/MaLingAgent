package cn.adgry.maling.util

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

internal interface TtsEngine {
    fun setLanguage(locale: Locale): Int
    fun setSpeechRate(rate: Float): Int
    fun speak(text: String, queueMode: Int, utteranceId: String): Int
    fun stop(): Int
    fun shutdown()
    fun setListener(
        onDone: (String?) -> Unit,
        onError: (String?) -> Unit,
        onStop: (String?, Boolean) -> Unit,
    )
}

private class AndroidTtsEngine(
    appContext: Context,
    onInit: (Int) -> Unit,
) : TtsEngine {
    private val tts = TextToSpeech(appContext) { status -> onInit(status) }

    override fun setLanguage(locale: Locale): Int = tts.setLanguage(locale)

    override fun setSpeechRate(rate: Float): Int = tts.setSpeechRate(rate)

    override fun speak(text: String, queueMode: Int, utteranceId: String): Int =
        tts.speak(text, queueMode, Bundle(), utteranceId)

    override fun stop(): Int = tts.stop()

    override fun shutdown() {
        tts.shutdown()
    }

    override fun setListener(
        onDone: (String?) -> Unit,
        onError: (String?) -> Unit,
        onStop: (String?, Boolean) -> Unit,
    ) {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) = onDone(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = onError(utteranceId)

            override fun onError(utteranceId: String?, errorCode: Int) = onError(utteranceId)

            override fun onStop(utteranceId: String?, interrupted: Boolean) = onStop(utteranceId, interrupted)
        })
    }
}

/**
 * 零增量原生 Android TTS 朗读器：
 * - 使用系统 TextToSpeech，不增加 APK 体积，不需要录音权限
 * - 朗读前自动剥离代码块、LaTeX 公式、URL、表格语法及 Markdown 符号
 * - 自动按句切分（< 3500 字符），避免系统 4000 字符截断
 */
class TtsSpeaker internal constructor(
    private val engineFactory: (onInit: (Int) -> Unit) -> TtsEngine,
    private val onError: ((String) -> Unit)? = null,
) {
    constructor(
        context: Context,
        onError: ((String) -> Unit)? = null,
    ) : this(
        engineFactory = { onInit -> AndroidTtsEngine(context.applicationContext, onInit) },
        onError = onError,
    )

    private val lock = Any()

    private var engine: TtsEngine? = null
    private var creating = false
    private var shutdownGeneration = 0
    private var initialized = false
    private var initFailed = false
    private var pendingSpeak: Pair<String, List<String>>? = null
    private var activeFinalUtteranceId: String? = null

    private val _speakingMsgId = MutableStateFlow<String?>(null)
    val speakingMsgId: StateFlow<String?> = _speakingMsgId.asStateFlow()

    private val _speechRate = MutableStateFlow(1.0f)
    val speechRate: StateFlow<Float> = _speechRate.asStateFlow()

    /** 切换某条消息的朗读状态；返回 true 表示已开始朗读，false 表示已停止、无可朗读正文或朗读失败 */
    fun toggle(msgId: String, markdown: String): Boolean {
        if (_speakingMsgId.value == msgId) {
            stop()
            return false
        }
        return speak(msgId, markdown)
    }

    /** 朗读指定消息（自动清洗 Markdown / 代码 / 公式 / URL）；返回 false 表示无有效正文或同步入队失败 */
    fun speak(msgId: String, markdown: String): Boolean {
        val cleaned = stripForSpeech(markdown)
        val chunks = chunkForSpeech(cleaned)
        if (chunks.isEmpty()) {
            stop()
            return false
        }

        var needCreate = false
        var myGen = 0
        var syncError: String? = null
        synchronized(lock) {
            if (initFailed) {
                initFailed = false
                engine = null
            }
            _speakingMsgId.value = msgId
            if (engine == null && !creating) {
                creating = true
                myGen = shutdownGeneration
                pendingSpeak = msgId to chunks
                needCreate = true
            } else if (engine == null || !initialized) {
                pendingSpeak = msgId to chunks
            } else {
                syncError = enqueueChunksLocked(msgId, chunks)
            }
        }

        if (syncError != null) {
            onError?.invoke(syncError!!)
            return false
        }

        if (needCreate) {
            var createdRef: TtsEngine? = null
            var initStatusEarly: Int? = null
            val created = runCatching {
                engineFactory { status ->
                    var callbackErr: String? = null
                    synchronized(lock) {
                        val target = createdRef
                        if (target == null) {
                            initStatusEarly = status
                        } else {
                            callbackErr = handleInitLocked(target, status)
                        }
                    }
                    if (callbackErr != null) {
                        onError?.invoke(callbackErr!!)
                    }
                }
            }.getOrNull()

            var createErr: String? = null
            synchronized(lock) {
                creating = false
                if (created == null) {
                    if (myGen == shutdownGeneration) {
                        initialized = false
                        initFailed = true
                        pendingSpeak = null
                        activeFinalUtteranceId = null
                        _speakingMsgId.value = null
                        createErr = ERR_INIT_FAILED
                    }
                } else if (myGen != shutdownGeneration) {
                    runCatching { created.shutdown() }
                } else {
                    createdRef = created
                    engine = created
                    val early = initStatusEarly
                    if (early != null) {
                        createErr = handleInitLocked(created, early)
                    }
                }
            }
            if (createErr != null) {
                onError?.invoke(createErr!!)
                return false
            }
        }
        return true
    }

    fun setRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 2.0f)
        _speechRate.value = clamped
        synchronized(lock) {
            runCatching { engine?.setSpeechRate(clamped) }
        }
    }

    fun stop() {
        synchronized(lock) {
            pendingSpeak = null
            activeFinalUtteranceId = null
            _speakingMsgId.value = null
            runCatching { engine?.stop() }
        }
    }

    fun shutdown() {
        synchronized(lock) {
            shutdownGeneration++
            creating = false
            pendingSpeak = null
            activeFinalUtteranceId = null
            _speakingMsgId.value = null
            initialized = false
            runCatching {
                engine?.stop()
                engine?.shutdown()
            }
            engine = null
        }
    }

    private fun handleInitLocked(target: TtsEngine, status: Int): String? {
        if (engine !== target) {
            runCatching { target.shutdown() }
            return null
        }
        return if (status == TTS_SUCCESS) {
            initialized = true
            attachListenerLocked(target)
            val pending = pendingSpeak
            pendingSpeak = null
            if (pending != null && _speakingMsgId.value == pending.first) {
                enqueueChunksLocked(pending.first, pending.second)
            } else {
                null
            }
        } else {
            initialized = false
            initFailed = true
            pendingSpeak = null
            activeFinalUtteranceId = null
            _speakingMsgId.value = null
            runCatching { target.shutdown() }
            engine = null
            ERR_INIT_FAILED
        }
    }

    private fun attachListenerLocked(target: TtsEngine) {
        target.setListener(
            onDone = { utteranceId ->
                synchronized(lock) {
                    if (utteranceId != null && utteranceId == activeFinalUtteranceId) {
                        activeFinalUtteranceId = null
                        _speakingMsgId.value = null
                    }
                }
            },
            onError = { utteranceId ->
                val cleared = clearIfMatching(utteranceId)
                if (cleared) onError?.invoke(ERR_SPEAK_FAILED)
            },
            onStop = { utteranceId, interrupted ->
                if (!interrupted) clearIfMatching(utteranceId)
            },
        )
    }

    private fun clearIfMatching(utteranceId: String?): Boolean {
        synchronized(lock) {
            val curId = _speakingMsgId.value ?: return false
            if (utteranceId == null || utteranceId.startsWith("${curId}_")) {
                activeFinalUtteranceId = null
                _speakingMsgId.value = null
                return true
            }
            return false
        }
    }

    private fun enqueueChunksLocked(msgId: String, chunks: List<String>): String? {
        val eng = engine ?: run {
            activeFinalUtteranceId = null
            _speakingMsgId.value = null
            return ERR_INIT_FAILED
        }
        val fullSample = chunks.firstOrNull().orEmpty()
        val hasCjk = fullSample.any { ch ->
            ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF
        }
        val preferredLocale = if (hasCjk) Locale.SIMPLIFIED_CHINESE else Locale.getDefault()
        runCatching {
            val res = eng.setLanguage(preferredLocale)
            if (res == TTS_LANG_MISSING_DATA || res == TTS_LANG_NOT_SUPPORTED) {
                eng.setLanguage(Locale.getDefault())
            }
            eng.setSpeechRate(_speechRate.value)
        }
        val finalUid = "${msgId}_${chunks.lastIndex}"
        activeFinalUtteranceId = finalUid
        chunks.forEachIndexed { idx, chunk ->
            val mode = if (idx == 0) TTS_QUEUE_FLUSH else TTS_QUEUE_ADD
            val uid = "${msgId}_$idx"
            val rc = runCatching { eng.speak(chunk, mode, uid) }.getOrDefault(TTS_ERROR)
            if (rc != TTS_SUCCESS) {
                activeFinalUtteranceId = null
                _speakingMsgId.value = null
                runCatching { eng.stop() }
                return ERR_SPEAK_FAILED
            }
        }
        return null
    }

    companion object {
        internal const val TTS_SUCCESS = 0
        internal const val TTS_ERROR = -1
        internal const val TTS_QUEUE_FLUSH = 0
        internal const val TTS_QUEUE_ADD = 1
        internal const val TTS_LANG_MISSING_DATA = -1
        internal const val TTS_LANG_NOT_SUPPORTED = -2
        internal const val ERR_INIT_FAILED = "系统语音引擎初始化失败"
        internal const val ERR_SPEAK_FAILED = "语音朗读失败，请检查系统语音引擎"
        private val FENCED_CODE_BACKTICK = Regex("```[^\\n]*\\n?[\\s\\S]*?(?:```|$)")
        private val FENCED_CODE_TILDE = Regex("~~~[^\\n]*\\n?[\\s\\S]*?(?:~~~|$)")
        private val DISPLAY_LATEX_DOLLAR = Regex("\\$\\$[\\s\\S]*?(?:\\$\\$|$)")
        private val DISPLAY_LATEX_BRACKET = Regex("\\\\\\[[\\s\\S]*?(?:\\\\\\]|$)")
        private val INLINE_LATEX_PAREN = Regex("\\\\\\([\\s\\S]*?\\\\\\)")
        // Pandoc 风格行内公式：首尾无空格，避免误伤 $10 to $20 货币文本
        private val INLINE_LATEX_DOLLAR = Regex("(?<!\\\\)(?<!\\$)\\$(?!\\s)([^$\\n]+?)(?<!\\s)\\$(?!\\$)")
        private val MD_IMAGE = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
        private val MD_LINK = Regex("\\[([^\\]]+)\\]\\((?:[^()\\s]+|\\([^()]*\\))*\\)")
        private val BARE_URL = Regex("https?://[^\\s\\)\\]>\"'，。！？；：、]+|www\\.[^\\s\\)\\]>\"'，。！？；：、]+")
        private val TABLE_SEP_LINE = Regex("^\\s*\\|?(?:\\s*:?-{1,}:?\\s*\\|)+\\s*:?-{1,}:?\\s*\\|?\\s*$", RegexOption.MULTILINE)
        private val HTML_TAG = Regex("</?[a-zA-Z][^>]*>")
        private val INLINE_CODE = Regex("`+([^`\\n]+?)`+")
        private val HEADING_PREFIX = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
        private val BLOCKQUOTE_PREFIX = Regex("(?m)^\\s{0,3}(?:>\\s*)+")
        private val HORIZONTAL_RULE = Regex("(?m)^\\s*([-*_])(?:\\s*\\1){2,}\\s*$")
        private val TASK_LIST_PREFIX = Regex("(?m)^\\s*[-*+]\\s+\\[[ xX]\\]\\s+")
        private val UNORDERED_LIST_PREFIX = Regex("(?m)^\\s*[-*+]\\s+")
        private val BOLD_STAR = Regex("\\*\\*([^*\\n]+?)\\*\\*")
        private val BOLD_UNDER = Regex("(?<![A-Za-z0-9_])__([^_\\n]+?)__(?![A-Za-z0-9_])")
        private val STRIKE = Regex("~~([^~\\n]+?)~~")
        private val ITALIC_STAR = Regex("(?<!\\*)\\*([^*\\n]+?)\\*(?!\\*)")
        private val ITALIC_UNDER = Regex("(?<![A-Za-z0-9_])_([^_\\n]+?)_(?![A-Za-z0-9_])")
        private val MULTI_SPACE = Regex("[ \\t]{2,}")
        private val MULTI_NEWLINE = Regex("\\n{3,}")

        /**
         * 纯 JVM 可测试清洗器：移除代码块、LaTeX 公式、URL、表格语法及 Markdown 标点，
         * 保留自然可读文本（并避免误删 $10 / $20 等货币金额）。
         */
        fun stripForSpeech(markdown: String): String {
            if (markdown.isBlank()) return ""
            var s = markdown.replace("\r\n", "\n").replace('\r', '\n')

            // 1. 移除围栏代码块
            s = FENCED_CODE_BACKTICK.replace(s, "\n")
            s = FENCED_CODE_TILDE.replace(s, "\n")

            // 2. 移除块级与行内 LaTeX 公式
            s = DISPLAY_LATEX_DOLLAR.replace(s, " ")
            s = DISPLAY_LATEX_BRACKET.replace(s, " ")
            s = INLINE_LATEX_PAREN.replace(s, " ")
            s = INLINE_LATEX_DOLLAR.replace(s) { m ->
                val inner = m.groupValues[1]
                val hasMathHint = inner.contains('\\') || inner.contains('^') || inner.contains('_') || inner.contains('=')
                val hasCjk = inner.any { it.code in 0x4E00..0x9FFF }
                // 避免误伤 "$10 to $20" / "$10到$20" / "$10-$20" 等货币文本
                val looksLikeCurrencySpan = !hasMathHint && (
                    hasCjk ||
                        Regex("^\\d+(?:[.,]\\d+)?(?:\\s+.*|[-~].*)$").matches(inner)
                    )
                if (looksLikeCurrencySpan) m.value else " "
            }

            // 3. 图片移除、链接保留文字、移除裸 URL
            s = MD_IMAGE.replace(s, "")
            s = MD_LINK.replace(s) { it.groupValues[1] }
            s = BARE_URL.replace(s, "")

            // 4. 清理 Markdown 表格分隔线与竖线边框
            s = TABLE_SEP_LINE.replace(s, "")
            s = s.lines().joinToString("\n") { line ->
                val trimmed = line.trim()
                if (trimmed.contains('|') && (trimmed.startsWith('|') || trimmed.endsWith('|') || trimmed.count { it == '|' } >= 2)) {
                    trimmed.trim('|')
                        .split('|')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("，")
                } else {
                    line
                }
            }

            // 5. 移除 HTML 标签与行内代码反引号
            s = HTML_TAG.replace(s, "")
            s = INLINE_CODE.replace(s) { it.groupValues[1] }

            // 6. 移除标题、引用、分割线、列表符号与强调语法
            s = HORIZONTAL_RULE.replace(s, "")
            s = HEADING_PREFIX.replace(s, "")
            s = BLOCKQUOTE_PREFIX.replace(s, "")
            s = TASK_LIST_PREFIX.replace(s, "")
            s = UNORDERED_LIST_PREFIX.replace(s, "")

            // 反复剥离嵌套粗体/斜体/删除线
            repeat(2) {
                s = BOLD_STAR.replace(s) { it.groupValues[1] }
                s = BOLD_UNDER.replace(s) { it.groupValues[1] }
                s = STRIKE.replace(s) { it.groupValues[1] }
                s = ITALIC_STAR.replace(s) { it.groupValues[1] }
                s = ITALIC_UNDER.replace(s) { it.groupValues[1] }
            }

            // 7. 常见 HTML 实体与空白归一化
            s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")

            s = s.lines().joinToString("\n") { MULTI_SPACE.replace(it, " ").trim() }
            s = MULTI_NEWLINE.replace(s, "\n\n").trim()
            return s
        }

        /** 按句界切分长文本，确保每段不超过 Android TextToSpeech 上限 */
        fun chunkForSpeech(text: String, maxChunkLen: Int = 3500): List<String> {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return emptyList()
            val limit = maxChunkLen.coerceAtLeast(100)
            if (cleaned.length <= limit) return listOf(cleaned)

            val result = mutableListOf<String>()
            var pos = 0
            val sentenceBreaks = charArrayOf('。', '！', '？', '；', '\n', '.', '!', '?', ';')
            while (pos < cleaned.length) {
                val end = (pos + limit).coerceAtMost(cleaned.length)
                if (end == cleaned.length) {
                    val tail = cleaned.substring(pos).trim()
                    if (tail.isNotEmpty()) result += tail
                    break
                }
                var splitAt = -1
                val minSearch = pos + (limit / 2)
                for (i in end downTo minSearch) {
                    if (cleaned[i - 1] in sentenceBreaks) {
                        splitAt = i
                        break
                    }
                }
                if (splitAt <= pos) {
                    for (i in end downTo minSearch) {
                        if (cleaned[i - 1].isWhitespace()) {
                            splitAt = i
                            break
                        }
                    }
                }
                if (splitAt <= pos) splitAt = end
                val piece = cleaned.substring(pos, splitAt).trim()
                if (piece.isNotEmpty()) result += piece
                pos = splitAt
            }
            return result
        }
    }
}
