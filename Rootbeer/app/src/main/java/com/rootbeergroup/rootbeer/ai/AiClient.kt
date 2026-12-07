package com.rootbeergroup.rootbeer.ai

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
        onDelta: (String) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) throw AiException("No API endpoint is configured.")
        if (config.model.isBlank()) throw AiException("No model is configured.")
        val endpoint = endpointFor(config.baseUrl)
        val body = buildBody(config, messages)
        val connection = open(endpoint, config.apiKey, config.stream)
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw AiException(describeHttpError(code, connection))
            }
            return@withContext if (config.stream) {
                readStream(connection, onDelta)
            } else {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val content = extractContent(text)
                if (content.isNotEmpty()) onDelta(content)
                content
            }
        } finally {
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
            connectTimeout = 15_000
            readTimeout = if (stream) 120_000 else 60_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", if (stream) "text/event-stream" else "application/json")
            setRequestProperty("User-Agent", "ROOTBEER/1.20")
            if (!apiKey.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }
        return connection
    }

    private suspend fun readStream(
        connection: HttpURLConnection,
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
                val delta = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("delta")
                    ?.optString("content")
                    .orEmpty()
                if (delta.isNotEmpty()) {
                    output.append(delta)
                    onDelta(delta)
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
        val content = json.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            .orEmpty()
        if (content.isBlank()) {
            throw AiException("The response contained no message content.")
        }
        return content
    }

    private fun describeHttpError(code: Int, connection: HttpURLConnection): String {
        val detail = runCatching {
            connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        }.getOrDefault("")
        val message = runCatching {
            JSONObject(detail).optJSONObject("error")?.optString("message")
        }.getOrNull()
        val hint = when (code) {
            401, 403 -> " Check the API key."
            404 -> " Check the endpoint URL and the model name."
            429 -> " The provider is rate-limiting this key."
            in 500..599 -> " The provider reported a server error."
            else -> ""
        }
        val text = message?.takeIf { it.isNotBlank() } ?: detail.take(300).ifBlank { "no body" }
        return "HTTP $code: $text.$hint"
    }
}
