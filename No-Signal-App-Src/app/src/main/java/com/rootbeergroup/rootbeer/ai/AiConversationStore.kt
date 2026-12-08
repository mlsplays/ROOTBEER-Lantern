package com.rootbeergroup.rootbeer.ai

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Conversation(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messages: List<ChatMessage>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("updatedAt", updatedAt)
        .put(
            "messages",
            JSONArray().apply {
                messages.forEach { message ->
                    put(JSONObject().put("role", message.role).put("content", message.content))
                }
            },
        )
}

/**
 * Conversation history is real local storage: a JSON file in the app's private
 * directory, capped so it cannot grow without bound.
 */
class AiConversationStore(context: Context) {

    private val file = File(context.filesDir, "ai_conversations.json")
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<List<Conversation>> = _state.asStateFlow()

    @Synchronized
    fun upsert(conversation: Conversation) {
        val next = (listOf(conversation) + _state.value.filterNot { it.id == conversation.id })
            .sortedByDescending { it.updatedAt }
            .take(MAX_CONVERSATIONS)
        _state.value = next
        io.launch { save(next) }
    }

    fun newConversation(): Conversation = Conversation(
        id = UUID.randomUUID().toString(),
        title = "New conversation",
        updatedAt = System.currentTimeMillis(),
        messages = emptyList(),
    )

    @Synchronized
    fun delete(id: String) {
        val next = _state.value.filterNot { it.id == id }
        _state.value = next
        io.launch { save(next) }
    }

    @Synchronized
    fun clearAll() {
        _state.value = emptyList()
        runCatching { file.delete() }
    }

    private fun load(): List<Conversation> = runCatching {
        if (!file.isFile) return emptyList()
        val array = JSONArray(file.readText())
        buildList {
            for (i in 0 until array.length()) {
                val json = array.optJSONObject(i) ?: continue
                val messages = json.optJSONArray("messages") ?: JSONArray()
                add(
                    Conversation(
                        id = json.optString("id").ifBlank { UUID.randomUUID().toString() },
                        title = json.optString("title", "Conversation"),
                        updatedAt = json.optLong("updatedAt"),
                        messages = buildList {
                            for (m in 0 until messages.length()) {
                                val message = messages.optJSONObject(m) ?: continue
                                add(
                                    ChatMessage(
                                        role = message.optString("role", "user"),
                                        content = message.optString("content"),
                                    )
                                )
                            }
                        },
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(conversations: List<Conversation>) {
        runCatching {
            val array = JSONArray()
            conversations.forEach { array.put(it.toJson()) }
            val tmp = File(file.parentFile, file.name + ".new")
            tmp.writeText(array.toString())
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    companion object {
        private const val MAX_CONVERSATIONS = 30
    }
}
