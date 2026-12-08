package com.rootbeergroup.rootbeer.ai

import com.rootbeergroup.rootbeer.data.AI_BASE_URL
import com.rootbeergroup.rootbeer.data.FreeModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

data class ChatMessage(
    val role: String,
    val content: String,
) {
    fun toJson(): JSONObject = JSONObject().put("role", role).put("content", content)
}

data class AiConfig(
    val baseUrl: String,
    val apiKey: String?,
    val model: String,
    val systemPrompt: String,
    val temperature: Float,
    val stream: Boolean,
)

class AiException(message: String) : Exception(message)

/**
 * A small OpenAI-compatible chat client: `/chat/completions`, JSON, optional
 * server-sent-event streaming.
 *
 * There is deliberately no tool calling, no function execution and no device
 * access here.  The model returns text; the app never interprets that text as a
 * command.
 */
object AiClient {

    suspend fun send(
        config: AiConfig,
        messages: List<ChatMessage>,
        onReasoning: (String) -> Unit = {},
        onDelta: (String) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) throw AiException("No API endpoint is configured.")
        if (config.model.isBlank()) throw AiException("No model is configured.")
        val endpoint = endpointFor(config.baseUrl)
        val body = buildBody(config, messages)
        val connection = open(endpoint, config.apiKey, config.stream)
        val cancelHook = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { connection.disconnect() }
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw AiException(describeHttpError(code, connection))
            }
            return@withContext if (config.stream) {
                readStream(connection, onReasoning, onDelta)
            } else {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val content = extractContent(text)
                if (content.isNotEmpty()) onDelta(content)
                content
            }
        } finally {
            cancelHook?.dispose()
            connection.disconnect()
        }
    }

    /** A one-shot round trip used by the "Test connection" button. */
    suspend fun test(config: AiConfig): String = send(
        config = config.copy(stream = false, temperature = 0f),
        messages = listOf(
            ChatMessage("system", "You are a connection test. Reply with exactly: OK"),
            ChatMessage("user", "Reply with OK."),
        ),
    )

    /**
     * Reads OpenRouter's public catalogue and keeps the models that charge
     * nothing for both prompt and completion tokens and accept/return text.
     * Sorted by context window, so the UI shows the strongest options first.
     */
    suspend fun listFreeModels(apiKey: String?): List<FreeModel> = withContext(Dispatchers.IO) {
        val connection = (URL("$AI_BASE_URL/models").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 45_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-Title", "ROOTBEER")
            if (!apiKey.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw AiException(describeHttpError(code, connection))
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            parseFreeModels(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseFreeModels(body: String): List<FreeModel> {
        val root = runCatching { JSONObject(body) }.getOrElse {
            throw AiException("The model list was not JSON: ${body.take(160)}")
        }
        val data = root.optJSONArray("data") ?: return emptyList()
        val result = ArrayList<FreeModel>()
        for (i in 0 until data.length()) {
            val model = data.optJSONObject(i) ?: continue
            val pricing = model.optJSONObject("pricing") ?: continue
            val prompt = pricing.optString("prompt").toDoubleOrNull()
            val completion = pricing.optString("completion").toDoubleOrNull()
            if (prompt != 0.0 || completion != 0.0) continue
            val architecture = model.optJSONObject("architecture")
            if (!acceptsText(architecture?.optJSONArray("input_modalities"))) continue
            if (!acceptsText(architecture?.optJSONArray("output_modalities"))) continue
            val id = model.optString("id").trim()
            if (id.isBlank()) continue
            // Music generation and tool-call-only endpoints are not chat models.
            if (id.contains("lyria", ignoreCase = true) ||
                id.contains("toolcall", ignoreCase = true)
            ) {
                continue
            }
            result += FreeModel(
                id = id,
                label = model.optString("name").trim().ifBlank { id },
                context = model.optInt("context_length", 0),
                note = "Free on OpenRouter",
            )
        }
        return result.sortedWith(compareByDescending<FreeModel> { it.context }.thenBy { it.id })
    }

    private fun acceptsText(modalities: JSONArray?): Boolean {
        if (modalities == null) return true
        for (i in 0 until modalities.length()) {
            if (modalities.optString(i) == "text") return true
        }
        return false
    }

    private fun endpointFor(baseUrl: String): String {
        val cleaned = baseUrl.trim().trimEnd('/')
        if (cleaned.endsWith("/chat/completions")) return cleaned
        return "$cleaned/chat/completions"
    }

    private fun buildBody(config: AiConfig, messages: List<ChatMessage>): String {
        val array = JSONArray()
        if (config.systemPrompt.isNotBlank()) {
            array.put(ChatMessage("system", config.systemPrompt).toJson())
        }
        messages.forEach { array.put(it.toJson()) }
        return JSONObject()
            .put("model", config.model)
            .put("messages", array)
            .put("stream", config.stream)
            .put("temperature", config.temperature.toDouble())
            .toString()
    }

    private fun open(endpoint: String, apiKey: String?, stream: Boolean): HttpURLConnection {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", if (stream) "text/event-stream" else "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-Title", "ROOTBEER")
            setRequestProperty("HTTP-Referer", "https://github.com/mlsplays/ROOTBEER-Lantern")
            if (!apiKey.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }
        return connection
    }

    private suspend fun readStream(
        connection: HttpURLConnection,
        onReasoning: (String) -> Unit,
        onDelta: (String) -> Unit,
    ): String {
        val output = StringBuilder()
        connection.inputStream.bufferedReader().use { reader ->
            while (true) {
                coroutineContext.ensureActive()
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                if (payload.isEmpty()) continue
                val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                json.optJSONObject("error")?.let { error ->
                    throw AiException(
                        error.optString("message", "The provider returned an error mid-stream.")
                    )
                }
                val delta = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("delta")
                    ?: continue
                // Reasoning models stream their chain of thought separately.
                // Surface it as progress so a long think never looks like a
                // stalled request.
                val reasoning = delta.optNonNullString("reasoning")
                    .ifEmpty { delta.optNonNullString("reasoning_content") }
                if (reasoning.isNotEmpty()) onReasoning(reasoning)
                val content = delta.optNonNullString("content")
                if (content.isNotEmpty()) {
                    output.append(content)
                    onDelta(content)
                }
            }
        }
        if (output.isEmpty()) {
            throw AiException("The server closed the stream without sending any text.")
        }
        return output.toString()
    }

    private fun extractContent(body: String): String {
        val json = runCatching { JSONObject(body) }.getOrElse {
            throw AiException("The server did not return JSON: ${body.take(240)}")
        }
        json.optJSONObject("error")?.let { error ->
            throw AiException(error.optString("message", "The provider returned an error."))
        }
        val choice = json.optJSONArray("choices")?.optJSONObject(0)
        val message = choice?.optJSONObject("message")
        val content = message?.optNonNullString("content").orEmpty()
        if (content.isBlank()) {
            val finish = choice?.optNonNullString("finish_reason").orEmpty()
            val reasoning = message?.optNonNullString("reasoning").orEmpty()
            if (finish == "length" && reasoning.isNotBlank()) {
                throw AiException(
                    "The model spent its whole reply on reasoning tokens. Send again " +
                        "or choose a faster free model."
                )
            }
            throw AiException("The response contained no message content.")
        }
        return content
    }

    private fun JSONObject.optNonNullString(key: String): String =
        if (isNull(key)) "" else optString(key, "")

    private fun describeHttpError(code: Int, connection: HttpURLConnection): String {
        val detail = runCatching {
            connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        }.getOrDefault("")
        val message = runCatching {
            JSONObject(detail).optJSONObject("error")?.optString("message")
        }.getOrNull()
        val hint = when (code) {
            401, 403 -> " Check the API key."
            404 -> " Check the model name. On OpenRouter, free models also need " +
                "free endpoints enabled in the account's Privacy settings."
            429 -> " The provider is rate-limiting this model; try Free Models Router or Nemotron 3.5 Lightning in Setup."
            in 500..599 -> " The provider reported a server error."
            else -> ""
        }
        val text = message?.takeIf { it.isNotBlank() } ?: detail.take(300).ifBlank { "no body" }
        return "HTTP $code: $text.$hint"
    }

    private const val USER_AGENT = "ROOTBEER/1.35"
}
