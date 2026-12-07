package com.rootbeergroup.rootbeer.data

/**
 * The assistant is documentation and explanation only. It has no tools and no
 * privileged channel: the app never turns model output into a shell command.
 */
const val DEFAULT_SYSTEM_PROMPT: String =
    "You are the ROOTBEER assistant, built into an Android and Meta Quest " +
        "development toolkit. You explain Android and Quest terminology, interpret " +
        "logs and diagnostic reports, explain compatibility errors, and help with " +
        "documentation.\n\n" +
        "You cannot run commands, change settings, or access the device. You must not " +
        "claim that you performed an action. When a fix needs a privileged operation, " +
        "explain what the user can do in ROOTBEER's Tools or Root screens and let them " +
        "confirm it themselves.\n\n" +
        "Be precise and concise. If you are not sure, say so and explain how the user " +
        "can check on their own device. Never invent device paths, package names or " +
        "API behaviour."

data class AiProvider(
    val id: String,
    val label: String,
    val baseUrl: String,
    val modelHint: String,
    val note: String,
)

/**
 * Well-known OpenAI-compatible endpoints. They all accept the same
 * `/chat/completions` request shape, so one client covers them; the model name
 * stays editable because providers rename models over time.
 */
val AI_PROVIDERS: List<AiProvider> = listOf(
    AiProvider(
        id = "openai",
        label = "OpenAI",
        baseUrl = "https://api.openai.com/v1",
        modelHint = "gpt-4o-mini",
        note = "Requires an API key from platform.openai.com.",
    ),
    AiProvider(
        id = "openrouter",
        label = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        modelHint = "openai/gpt-4o-mini",
        note = "One key for many vendors. Model names are vendor/model.",
    ),
    AiProvider(
        id = "groq",
        label = "Groq",
        baseUrl = "https://api.groq.com/openai/v1",
        modelHint = "llama-3.3-70b-versatile",
        note = "Low-latency hosted inference.",
    ),
    AiProvider(
        id = "ollama",
        label = "Ollama (local)",
        baseUrl = "http://127.0.0.1:11434/v1",
        modelHint = "llama3.1",
        note = "Runs on your own machine. No key required unless you set one.",
    ),
    AiProvider(
        id = "custom",
        label = "Custom endpoint",
        baseUrl = "",
        modelHint = "",
        note = "Any server that implements the OpenAI chat-completions API.",
    ),
)
