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

/**
 * OpenRouter is the only assistant backend in this build. The other presets
 * (OpenAI, Groq, Ollama, custom endpoints) were removed on purpose, so every
 * request goes to one endpoint.
 */
const val AI_BASE_URL: String = "https://openrouter.ai/api/v1"

data class FreeModel(
    val id: String,
    val label: String,
    val context: Int,
    val note: String,
)

/**
 * Free text models on OpenRouter at the time of this build. `pricing.prompt`
 * and `pricing.completion` are both "0" for each entry and each one accepts and
 * returns text. The list can be refreshed from `/models` at runtime, so a model
 * that disappears or is re-priced stops being offered.
 */
val FREE_MODELS: List<FreeModel> = listOf(
    FreeModel(
        id = "nvidia/nemotron-3-ultra-550b-a55b:free",
        label = "Nemotron 3 Ultra",
        context = 1_000_000,
        note = "550B MoE (55B active). The strongest free reasoning model.",
    ),
    FreeModel(
        id = "particle-ai/particle-1:free",
        label = "Particle-1",
        context = 1_048_576,
        note = "1M context agentic coding model built on DeepSeek V4.1 Flash.",
    ),
    FreeModel(
        id = "nvidia/nemotron-3.5-super-vl:free",
        label = "Nemotron 3.5 Super VL",
        context = 1_000_000,
        note = "120B MoE (12B active). Accepts text, images and video.",
    ),
    FreeModel(
        id = "nvidia/nemotron-3.5-lightning:free",
        label = "Nemotron 3.5 Lightning",
        context = 1_000_000,
        note = "30B MoE (3B active). The fastest free option.",
    ),
    FreeModel(
        id = "~recursive/flint-latest:free",
        label = "Flint (latest)",
        context = 262_144,
        note = "39.8B MoE coding model; always the newest Flint release.",
    ),
    FreeModel(
        id = "google/gemma-4-31b-it:free",
        label = "Gemma 4 31B",
        context = 262_144,
        note = "30.7B dense multimodal model from Google DeepMind.",
    ),
    FreeModel(
        id = "openrouter/free",
        label = "Free Models Router",
        context = 200_000,
        note = "Routes each request to whichever free model is available.",
    ),
)

val DEFAULT_FREE_MODEL: String = FREE_MODELS.first().id
