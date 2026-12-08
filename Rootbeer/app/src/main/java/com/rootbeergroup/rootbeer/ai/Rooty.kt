package com.rootbeergroup.rootbeer.ai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * The 25 things Rooty can do "for now". Every phrase is matched on word
 * boundaries after the wake phrase is removed; anything that is not an action
 * is sent to the assistant as a normal question.
 *
 * The actions are deliberately app-level only. Voice never gets a privileged
 * channel the typed assistant does not have: starting root still runs the same
 * confirmed flow, and no action interprets model output as a command.
 */
enum class RootyAction(
    val label: String,
    val spoken: String,
    val examples: List<String>,
) {
    HOME(
        "Open Home",
        "Opening Home.",
        listOf("open home", "go home", "go to home", "open the home screen", "home screen"),
    ),
    MODS(
        "Open Mods",
        "Opening Mods.",
        listOf("open mods", "go to mods", "open the mods screen", "mods", "mod manager"),
    ),
    ROOT(
        "Open Root",
        "Opening Root.",
        listOf("open root", "go to root", "open the root screen", "root screen", "root hub"),
    ),
    TOOLS(
        "Open Tools",
        "Opening Tools.",
        listOf("open tools", "go to tools", "open the tools screen", "tools"),
    ),
    DEVELOPER(
        "Open Developer Hub",
        "Opening Developer Hub.",
        listOf(
            "open developer hub",
            "open developer",
            "go to developer",
            "open the developer screen",
            "developer hub",
            "developer",
        ),
    ),
    SETTINGS(
        "Open Settings",
        "Opening Settings.",
        listOf("open settings", "open the settings", "go to settings", "open the settings screen", "settings"),
    ),
    AI(
        "Open Rooty",
        "Rooty is already open.",
        listOf("open assistant", "open rooty", "open the assistant", "go to the assistant", "open ai"),
    ),
    NEW_CHAT(
        "New conversation",
        "Starting a new conversation.",
        listOf("new conversation", "new chat", "new thread", "start a new conversation", "start a new chat"),
    ),
    CLEAR_CHAT(
        "Clear conversation",
        "Clearing this conversation.",
        listOf("clear conversation", "clear chat", "clear this conversation", "delete this conversation"),
    ),
    STOP(
        "Stop",
        "Stopped.",
        listOf("stop generating", "stop talking", "stop speaking", "be quiet", "stop the answer", "stop"),
    ),
    COPY_ANSWER(
        "Copy the answer",
        "Copied the answer.",
        listOf("copy the answer", "copy the last answer", "copy the response", "copy answer", "copy that", "copy"),
    ),
    READ_ANSWER(
        "Read the answer aloud",
        "",
        listOf("read the answer", "read the last answer", "read the response", "read answer", "read that aloud", "read aloud"),
    ),
    REPEAT(
        "Repeat",
        "",
        listOf("repeat that", "say that again", "say that one more time", "repeat"),
    ),
    CONNECT_ADB(
        "Connect ADB",
        "Connecting ADB.",
        listOf("connect adb", "connect to adb", "connect to the headset", "connect the headset"),
    ),
    DISCONNECT_ADB(
        "Disconnect ADB",
        "Disconnecting ADB.",
        listOf("disconnect adb", "disconnect from adb", "disconnect the headset", "disconnect"),
    ),
    CHECK_ROOT(
        "Check root",
        "Checking root status.",
        listOf("check root", "show root status", "is the device rooted", "is root active", "root status"),
    ),
    START_ROOT(
        "Open the root flow",
        "Opening the root flow. Confirm it on screen.",
        listOf("open the root flow", "start rooting", "start root", "begin rooting", "start the root flow", "root this headset", "root the headset"),
    ),
    CANCEL_ROOT(
        "Cancel rooting",
        "Cancelling the root session.",
        listOf("cancel rooting", "cancel the root flow", "cancel root", "stop the root session", "stop rooting"),
    ),
    ROOT_APPS(
        "Open root apps",
        "Opening root apps.",
        listOf("open root apps", "show root apps", "manage root apps", "root apps"),
    ),
    CPU(
        "Open CPU governor",
        "Opening the CPU governor.",
        listOf("open cpu", "open the cpu screen", "show cpu", "cpu governor", "cpu screen"),
    ),
    DIAGNOSTICS(
        "Export diagnostics",
        "Creating a diagnostic report.",
        listOf("export diagnostics", "export a diagnostic report", "make a report", "diagnostic report", "export a report", "diagnostics"),
    ),
    CHECK_UPDATES(
        "Check for updates",
        "Checking for updates.",
        listOf("check for updates", "check for an update", "look for updates", "check updates", "check update"),
    ),
    WIRELESS_SETTINGS(
        "Open wireless settings",
        "Opening wireless settings.",
        listOf("open wireless settings", "open wireless debugging settings", "wireless debugging settings", "wireless settings", "wireless debugging"),
    ),
    STATUS(
        "Device status",
        "",
        listOf("show me the status", "show status", "what is the status", "device status", "status"),
    ),
    ROOT_SHELL(
        "Open Root Shell",
        "Opening Root Shell.",
        listOf("open root shell", "root shell", "open terminal", "shell"),
    ),
    POWER_CONTROLS(
        "Open Power & Magisk",
        "Opening Power and Magisk controls.",
        listOf("open power controls", "power controls", "power and magisk", "power menu"),
    ),
    MAGISK_DOCTOR(
        "Open Magisk Doctor",
        "Opening Magisk Doctor.",
        listOf("open magisk doctor", "magisk doctor", "repair magisk", "fix magisk", "check magisk"),
    ),
    MAGISK_MODULES(
        "Open Magisk Modules",
        "Opening Magisk Modules.",
        listOf("open magisk modules", "magisk modules", "show modules", "manage modules"),
    ),
    RESTART_MAGISK(
        "Restart Magisk Manager",
        "Restarting Magisk Manager.",
        listOf("restart magisk", "refresh magisk", "reset magisk"),
    ),
    OPEN_MAGISK(
        "Open Magisk",
        "Opening Magisk.",
        listOf("open magisk", "launch magisk"),
    ),
    FRIDA_DOCTOR(
        "Open Frida Doctor",
        "Opening Frida Server Doctor.",
        listOf("open frida doctor", "frida doctor", "repair frida", "fix frida", "check frida"),
    ),
    SYSTEM_MONITOR(
        "Open System Monitor",
        "Opening Live System Monitor.",
        listOf("open system monitor", "system monitor", "show thermals", "show battery"),
    ),
    HELP(
        "Help",
        "",
        listOf("what can you do", "show commands", "list commands", "list your actions", "help"),
    )
}

sealed interface RootyCommand {
    data class Act(val action: RootyAction) : RootyCommand
    data class Ask(val text: String) : RootyCommand
    data object None : RootyCommand
}

/**
 * Pure parser so the wake phrase and all 25 actions can be unit-tested without
 * Android. Matching is word-boundary based; the longest alias wins, which keeps
 * "disconnect adb" from matching "connect adb" and "open root apps" from
 * matching "open root".
 */
object RootyParser {

    private val WAKE = Regex("""\bhey[\s,]+rooty\b[,.!?]*\s*""", RegexOption.IGNORE_CASE)

    private val POLITE = listOf("please ", "can you ", "could you ", "would you ", "will you ")

    private val ALIASES: List<Pair<Regex, RootyAction>> = RootyAction.entries
        .flatMap { action -> action.examples.map { alias -> alias to action } }
        .sortedByDescending { it.first.length }
        .map { (alias, action) ->
            Regex("""\b${Regex.escape(alias)}\b""") to action
        }

    fun hasWake(text: String): Boolean = WAKE.containsMatchIn(text)

    fun parse(transcript: String, requireWake: Boolean, exact: Boolean = false): RootyCommand {
        val text = transcript.trim()
        if (text.isEmpty()) return RootyCommand.None
        val woke = hasWake(text)
        if (requireWake && !woke) return RootyCommand.None
        // Keep the user's punctuation for the model; only a bare wake phrase
        // (optionally followed by punctuation) counts as an empty request.
        val remainder = (if (woke) text.replaceFirst(WAKE, "") else text).trim()
        if (remainder.isBlank() || remainder.all { it in ",.!?;:" }) {
            return RootyCommand.Act(RootyAction.HELP)
        }
        // Actions are imperative. A leading polite prefix is allowed, but the
        // phrase must start with the alias, so "how do I open root?" is a
        // question instead of a navigation command.
        var candidate = normalize(remainder)
        while (true) {
            val prefix = POLITE.firstOrNull { candidate.startsWith(it) } ?: break
            candidate = candidate.removePrefix(prefix).trim()
        }
        if (exact) candidate = candidate.removeSuffix(" please").trim()
        val action = if (exact) {
            // Typed chat must not turn "settings keep resetting" into a screen
            // change: only an exact action phrase (after the wake/polite
            // prefixes) executes. Voice keeps the more forgiving prefix match.
            ALIASES.firstOrNull { (pattern, _) -> pattern.matches(candidate) }?.second
        } else {
            ALIASES.firstOrNull { (pattern, _) ->
                pattern.find(candidate)?.range?.first == 0
            }?.second
        }
        return if (action != null) RootyCommand.Act(action) else RootyCommand.Ask(remainder)
    }

    /**
     * Appended to the model's system instructions. The model still cannot run
     * anything; the app routes actions locally before a request is made.
     */
    fun promptGuide(): String =
        "Rooty has ${RootyAction.entries.size} local app actions, executed by the app: " +
            RootyAction.entries.joinToString(", ") { it.examples.first() } +
            ". You cannot execute these actions and must not claim to. If the user asks " +
            "for one, say the app handles it locally; they can type the phrase or say " +
            "\"Hey Rooty, <action>\". Opening the root flow never starts it: the flow's " +
            "on-screen confirmation still decides. You may explain what an action opens."

    /** The phrase list shown in Setup and spoken by the help action. */
    fun helpText(): String =
        "Rooty knows ${RootyAction.entries.size} actions. " +
            RootyAction.entries.joinToString(", ") { it.examples.first() } +
            ". Say, Hey Rooty, then the action."

    private fun normalize(value: String): String = value
        .lowercase(Locale.US)
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
}

/**
 * System text-to-speech. Markdown is stripped and long answers are truncated so
 * a code dump does not read for minutes.
 */
internal object RootySpeech {
    fun cleanForSpeech(text: String): String = text
        .replace(Regex("""```.*?```""", RegexOption.DOT_MATCHES_ALL), " Code block omitted. ")
        .replace(Regex("""\[(.*?)]\((.*?)\)"""), "\$1")
        .replace(Regex("""[*_`#>|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .replace(Regex("""\s+([.,!?;:])"""), "\$1")
        .trim()
        .take(2000)
}

@Suppress("DEPRECATION")
class RootySpeaker(context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private var destroyed = false
    private var speaking = false
    private var shutdownPending = false
    private var pending: String? = null
    private var generation = 0
    private var completedGeneration = -1
    private var watchdog: Runnable? = null
    private var initWatchdog: Runnable? = null

    var beforeSpeak: (() -> Unit)? = null
    var onDone: (() -> Unit)? = null

    /** Called when Android has no usable engine, or an engine accepts an
     *  utterance and then never starts it (Meta's TTS is disabled on some
     *  headsets, for example). */
    var onUnavailable: (() -> Unit)? = null

    init {
        val timeout = Runnable {
            if (!ready && !failed) {
                failed = true
                pending = null
                onUnavailable?.invoke()
                onDone?.invoke()
            }
        }
        initWatchdog = timeout
        handler.postDelayed(timeout, 6_000)
        tts = TextToSpeech(context.applicationContext) { status ->
            handler.post {
                if (destroyed) {
                    runCatching { tts?.shutdown() }
                    tts = null
                    return@post
                }
                initWatchdog?.let { handler.removeCallbacks(it) }
                initWatchdog = null
                ready = status == TextToSpeech.SUCCESS
                failed = !ready
                if (ready) {
                    runCatching { tts?.language = Locale.US }
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            handler.post {
                                if (!destroyed && utteranceId == currentId() &&
                                    completedGeneration != generation
                                ) {
                                    watchdog?.let { handler.removeCallbacks(it) }
                                    watchdog = null
                                    speaking = true
                                }
                            }
                        }

                        override fun onDone(utteranceId: String?) = complete(utteranceId)

                        override fun onError(utteranceId: String?) = complete(utteranceId)

                        override fun onStop(utteranceId: String?, interrupted: Boolean) =
                            complete(utteranceId)
                    })
                    pending?.let { speakNow(it) }
                    pending = null
                } else {
                    pending = null
                    onUnavailable?.invoke()
                    onDone?.invoke()
                }
            }
        }
    }

    fun say(text: String) {
        val clean = RootySpeech.cleanForSpeech(text)
        if (clean.isBlank()) return
        if (failed) {
            handler.post { onUnavailable?.invoke() }
            return
        }
        beforeSpeak?.invoke()
        if (ready) speakNow(clean) else pending = clean
    }

    fun stop(resumeListener: Boolean = true) {
        // Invalidate callbacks from the utterance being stopped, then resume
        // the listener ourselves: some engines never report onStop.
        generation++
        completedGeneration = generation
        pending = null
        watchdog?.let { handler.removeCallbacks(it) }
        watchdog = null
        speaking = false
        runCatching { tts?.stop() }
        if (resumeListener) {
            handler.post {
                onDone?.invoke()
                if (shutdownPending) shutdown()
            }
        } else if (shutdownPending) {
            shutdown()
        }
    }

    fun shutdown() {
        destroyed = true
        shutdownPending = false
        speaking = false
        pending = null
        failed = true
        generation++
        completedGeneration = generation
        watchdog?.let { handler.removeCallbacks(it) }
        watchdog = null
        initWatchdog?.let { handler.removeCallbacks(it) }
        initWatchdog = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    /** Let a confirmation finish after the screen is left, then release TTS. */
    fun shutdownWhenIdle() {
        if (speaking) shutdownPending = true else shutdown()
    }

    private fun currentId(): String = "rooty-$generation"

    private fun complete(utteranceId: String?) {
        if (utteranceId != currentId()) return
        completeCurrent(unavailable = false)
    }

    private fun completeCurrent(unavailable: Boolean) {
        val gen = generation
        handler.post {
            if (gen != generation || completedGeneration == gen) return@post
            completedGeneration = gen
            watchdog?.let { handler.removeCallbacks(it) }
            watchdog = null
            speaking = false
            if (unavailable) onUnavailable?.invoke()
            onDone?.invoke()
            if (shutdownPending) shutdown()
        }
    }

    private fun speakNow(text: String) {
        val service = tts ?: return
        generation++
        completedGeneration = -1
        val id = currentId()
        speaking = true
        watchdog?.let { handler.removeCallbacks(it) }
        val timeout = Runnable {
            if (id == currentId()) completeCurrent(unavailable = true)
        }
        watchdog = timeout
        handler.postDelayed(timeout, 4_000)
        if (service.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            completeCurrent(unavailable = true)
        }
    }

}

/**
 * Thin SpeechRecognizer wrapper. It listens while the AI screen is open and the
 * user has turned Rooty on; Android does not allow an ordinary app to run an
 * always-on hotword. Partial results are passed through for display, final
 * results for dispatch, and the recognizer restarts itself in hands-free mode.
 */
class RootyListener(
    private val context: Context,
    private val onTranscript: (text: String, isFinal: Boolean) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onStopped: () -> Unit = {},
) {

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var handsFree = false
    private var listening = false
    private var suspended = false
    private var foreground = true
    private var destroyed = false
    private var lastFinal = ""
    private var lastFinalAt = 0L

    fun isAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(context)
    }.getOrDefault(false)

    fun isHandsFree(): Boolean = handsFree

    /** Backgrounding the app must never leave the microphone armed. */
    fun setForeground(value: Boolean) {
        foreground = value
        if (value) {
            resumeIfHandsFree()
        } else if (handsFree) {
            pause("Voice paused in the background")
        }
    }

    /** Returns whether listening actually started. */
    fun setHandsFree(enabled: Boolean): Boolean {
        handsFree = enabled
        return if (enabled) {
            suspended = false
            start()
        } else {
            pause("Voice off")
            false
        }
    }

    fun pause(reason: String = "") {
        suspended = true
        listening = false
        handler.removeCallbacksAndMessages(null)
        runCatching { recognizer?.cancel() }
        if (reason.isNotBlank()) onStatus(reason)
    }

    fun resumeIfHandsFree() {
        if (!handsFree || destroyed || !foreground) return
        suspended = false
        handler.postDelayed({
            if (handsFree && !destroyed && !listening && !suspended && foreground) start()
        }, 400L)
    }

    fun start(): Boolean {
        if (destroyed || !foreground) return false
        if (listening) return true
        if (!isAvailable()) {
            handsFree = false
            onStatus("Speech recognition is not available on this device")
            onStopped()
            return false
        }
        suspended = false
        val active = recognizer ?: runCatching { create() }.getOrElse {
            handsFree = false
            onStatus(it.message ?: "Could not create the speech recognizer")
            onStopped()
            return false
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        listening = true
        return runCatching { active.startListening(intent) }
            .onFailure {
                listening = false
                handsFree = false
                onStatus(it.message ?: "Could not start voice recognition")
                onStopped()
            }
            .isSuccess
    }

    fun destroy() {
        destroyed = true
        handsFree = false
        listening = false
        handler.removeCallbacksAndMessages(null)
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun create(): SpeechRecognizer {
        val created = SpeechRecognizer.createSpeechRecognizer(context)
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                onStatus("Listening for “Hey Rooty”…")
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                listening = false
                // Some recognizers never deliver results after end-of-speech.
                // Re-arm if neither results nor an error arrive.
                handler.postDelayed({
                    if (handsFree && !destroyed && !listening && !suspended && foreground) start()
                }, 4_000L)
            }

            override fun onError(error: Int) {
                listening = false
                handler.removeCallbacksAndMessages(null)
                errorText(error)?.let(onStatus)
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    handsFree = false
                    onStopped()
                    return
                }
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_CLIENT
                ) {
                    runCatching { recognizer?.cancel() }
                    runCatching { recognizer?.destroy() }
                    recognizer = null
                }
                scheduleRestart()
            }

            override fun onResults(results: Bundle?) {
                listening = false
                handler.removeCallbacksAndMessages(null)
                deliver(results, final = true)
                scheduleRestart()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                deliver(partialResults, final = false)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recognizer = created
        return created
    }

    private fun deliver(results: Bundle?, final: Boolean) {
        val text = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()
        if (text.isBlank()) return
        if (final) {
            val now = System.currentTimeMillis()
            if (text.equals(lastFinal, ignoreCase = true) && now - lastFinalAt < 1_500L) return
            lastFinal = text
            lastFinalAt = now
        }
        onTranscript(text, final)
    }

    private fun scheduleRestart() {
        if (!handsFree || destroyed || suspended || !foreground) return
        handler.postDelayed({
            if (handsFree && !destroyed && !listening && !suspended && foreground) start()
        }, 700L)
    }

    private fun errorText(error: Int): String? = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Microphone error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER,
        -> "The speech service is unreachable"
        SpeechRecognizer.ERROR_CLIENT -> "The speech recognizer stopped"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> null
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        -> null
        else -> null
    }
}
