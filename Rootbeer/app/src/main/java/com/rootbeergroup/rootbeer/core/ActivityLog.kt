package com.rootbeergroup.rootbeer.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ActivityEvent(
    val id: Long,
    val at: Long,
    val category: String,
    val title: String,
    val detail: String = "",
    val ok: Boolean = true,
)

/**
 * A real, durable record of what the user asked the app to do.
 *
 * Only operations that actually ran are recorded; a tap that opened a dialog is
 * not an operation.  Stored as JSON in the app's private files directory.
 */
class ActivityLog(context: Context) {

    private val file = File(context.filesDir, "activity.json")
    private val _state = MutableStateFlow(load())
    val state: StateFlow<List<ActivityEvent>> = _state.asStateFlow()

    @Synchronized
    fun record(category: String, title: String, detail: String = "", ok: Boolean = true) {
        val event = ActivityEvent(
            id = System.currentTimeMillis(),
            at = System.currentTimeMillis(),
            category = category,
            title = title,
            detail = detail,
            ok = ok,
        )
        val next = (listOf(event) + _state.value).take(MAX_EVENTS)
        _state.value = next
        save(next)
    }

    @Synchronized
    fun clear() {
        _state.value = emptyList()
        runCatching { file.delete() }
    }

    private fun load(): List<ActivityEvent> = runCatching {
        if (!file.isFile) return emptyList()
        val array = JSONArray(file.readText())
        buildList {
            for (i in 0 until array.length()) {
                val json = array.optJSONObject(i) ?: continue
                add(
                    ActivityEvent(
                        id = json.optLong("id"),
                        at = json.optLong("at"),
                        category = json.optString("category"),
                        title = json.optString("title"),
                        detail = json.optString("detail"),
                        ok = json.optBoolean("ok", true),
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun save(events: List<ActivityEvent>) {
        runCatching {
            val array = JSONArray()
            events.forEach { event ->
                array.put(
                    JSONObject()
                        .put("id", event.id)
                        .put("at", event.at)
                        .put("category", event.category)
                        .put("title", event.title)
                        .put("detail", event.detail)
                        .put("ok", event.ok)
                )
            }
            file.writeText(array.toString())
        }
    }

    companion object {
        private const val MAX_EVENTS = 200
    }
}
