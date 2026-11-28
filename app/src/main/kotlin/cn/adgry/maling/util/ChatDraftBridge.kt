package cn.adgry.maling.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ChatDraftPayload(
    val text: String = "",
    val fileRelPaths: List<String> = emptyList(),
    val externalUris: List<String> = emptyList(),
    val autoSend: Boolean = false,
    val openCamera: Boolean = false,
    val id: Long = System.nanoTime(),
)

object ChatDraftBridge {
    private val _pending = MutableStateFlow<ChatDraftPayload?>(null)
    val pending = _pending.asStateFlow()

    fun enqueue(payload: ChatDraftPayload) {
        synchronized(this) {
            _pending.value = payload
        }
    }

    fun consume(): ChatDraftPayload? = synchronized(this) {
        val current = _pending.value
        _pending.value = null
        current
    }
}
