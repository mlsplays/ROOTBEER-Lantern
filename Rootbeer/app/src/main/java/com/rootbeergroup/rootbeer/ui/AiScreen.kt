package com.rootbeergroup.rootbeer.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.ai.RootyAction
import com.rootbeergroup.rootbeer.ai.RootyCommand
import com.rootbeergroup.rootbeer.ai.RootyListener
import com.rootbeergroup.rootbeer.ai.RootyParser
import com.rootbeergroup.rootbeer.ai.RootySpeaker
import com.rootbeergroup.rootbeer.data.AI_BASE_URL
import com.rootbeergroup.rootbeer.data.DEFAULT_FREE_MODEL
import com.rootbeergroup.rootbeer.data.FREE_MODELS
import com.rootbeergroup.rootbeer.data.FreeModel
import com.rootbeergroup.rootbeer.ai.AiClient
import com.rootbeergroup.rootbeer.ai.AiConfig
import com.rootbeergroup.rootbeer.ai.ChatMessage
import com.rootbeergroup.rootbeer.ai.Conversation
import com.rootbeergroup.rootbeer.ai.MdBlock
import com.rootbeergroup.rootbeer.ai.Markdown
import com.rootbeergroup.rootbeer.data.AppSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class AiTab(val label: String) { CHAT("Chat"), CONFIG("Configuration") }

@Composable
fun AiScreen(
    app: RootbeerApp,
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    snackbarHostState: SnackbarHostState,
    onRootyAction: (RootyAction) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val deletedThreadIds = remember { mutableSetOf<String>() }
    val speaker = remember { RootySpeaker(context) }
    val conversations by app.conversations.state.collectAsState()
    var tab by remember { mutableStateOf(AiTab.CHAT) }
    var conversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var input by remember { mutableStateOf("") }
    var streaming by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var activeRequest by remember { mutableStateOf<Any?>(null) }
    var reasoningChars by remember { mutableStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var lastSpoken by remember { mutableStateOf("") }
    var typedAction by remember { mutableStateOf<RootyAction?>(null) }
    var actionNote by remember { mutableStateOf<String?>(null) }
    var showActions by remember { mutableStateOf(false) }

    fun speak(text: String) {
        if (!app.settings.state.value.rootySpeakReplies) return
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastSpoken = clean
        speaker.say(clean)
    }

    LaunchedEffect(conversationId) {
        val id = conversationId ?: return@LaunchedEffect
        val conversation = conversations.firstOrNull { it.id == id }
        if (conversation != null && !streaming) {
            messages = conversation.messages
        }
    }

    fun persist(msgs: List<ChatMessage>, id: String?) {
        val firstUser = msgs.firstOrNull { it.role == "user" }?.content.orEmpty()
        val conversation = Conversation(
            id = id ?: app.conversations.newConversation().id,
            title = firstUser.take(48).ifBlank { "New conversation" },
            updatedAt = System.currentTimeMillis(),
            messages = msgs,
        )
        app.conversations.upsert(conversation)
    }

    fun send() {
        val prompt = input.trim()
        if (prompt.isEmpty()) return
        // Typed actions use the same parser as voice. The model has no tools,
        // so routing an action through it would only produce a reply that
        // claims to have done something. Imperative phrases, including
        // "Hey Rooty, …", execute locally; questions still go to the model.
        // Parse before the streaming guard so "stop" works mid-answer.
        val command = RootyParser.parse(prompt, requireWake = false, exact = true)
        if (command is RootyCommand.Act) {
            input = ""
            typedAction = command.action
            return
        }
        if (streaming) return
        input = ""
        error = null
        reasoningChars = 0
        val request = Any()
        activeRequest = request
        val startedWith = conversationId
        val threadId = startedWith ?: app.conversations.newConversation().id
        messages = messages + ChatMessage("user", prompt) + ChatMessage("assistant", "")
        val index = messages.lastIndex
        streaming = true
        job = scope.launch {
            val history = messages.dropLast(1)
            val buffer = StringBuilder()
            try {
                val liveDeviceContext = buildString {
                    val adb = app.adb.state.value
                    val rooted = app.rootSession.state.value.rooted || app.rootStatus.value?.available == true
                    append("Live headset context: ")
                    append("model=${android.os.Build.MODEL} (${android.os.Build.DEVICE}), ")
                    append("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ")
                    append("ADB=${if (adb is AdbState.Connected) "connected" else "disconnected"}, ")
                    append("root=${if (rooted) "active" else "not active"}.")
                }
                val config = AiConfig(
                    baseUrl = AI_BASE_URL,
                    apiKey = app.aiKeys.load(),
                    model = settings.aiModel,
                    systemPrompt = settings.aiSystemPrompt + "\n\n" +
                        liveDeviceContext + "\n\n" + RootyParser.promptGuide(),
                    temperature = settings.aiTemperature,
                    stream = settings.aiStream,
                )
                val full = AiClient.send(
                    config = config,
                    messages = history,
                    onReasoning = { chunk ->
                        scope.launch {
                            if (activeRequest === request) {
                                reasoningChars += chunk.length
                            }
                        }
                    },
                ) { delta ->
                    buffer.append(delta)
                    val snapshot = buffer.toString()
                    scope.launch {
                        if (activeRequest === request) {
                            val updated = messages.toMutableList()
                            if (index in updated.indices) {
                                updated[index] = ChatMessage("assistant", snapshot)
                                messages = updated
                            }
                        }
                    }
                }
                if (buffer.isEmpty()) buffer.append(full)
            } catch (t: kotlinx.coroutines.CancellationException) {
                // The partial answer belongs to the thread this stream started
                // in. Persisting happens in finally, keyed by threadId, so a
                // conversation the user switched to is never overwritten.
                throw t
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            } finally {
                val text = buffer.toString()
                val finalMessages = if (text.isBlank()) history
                else history + ChatMessage("assistant", text)
                if (threadId !in deletedThreadIds) {
                    persist(finalMessages, threadId)
                }
                if (activeRequest === request) {
                    activeRequest = null
                    if (threadId !in deletedThreadIds) {
                        conversationId = threadId
                        messages = finalMessages
                    }
                    streaming = false
                }
                if (isActive && threadId !in deletedThreadIds) {
                    if (text.isNotBlank()) speak(text)
                    else error?.let { speak("The assistant failed: $it") }
                }
            }
        }
    }

    fun rootyStatus(): String {
        val adb = app.adb.state.value
        val adbText = when (adb) {
            is AdbState.Connected -> "ADB is connected"
            is AdbState.Connecting -> "ADB is connecting"
            else -> "ADB is not connected"
        }
        val rooted = app.rootSession.state.value.rooted || app.rootStatus.value?.available == true
        val rootText = if (rooted) "Root is active" else "Root is not active"
        val model = settings.aiModel.ifBlank { DEFAULT_FREE_MODEL }
        return "$rootText. $adbText. The model is $model."
    }

    fun runRootyAction(action: RootyAction) {
        actionNote = action.spoken.ifBlank { action.label }
        when (action) {
            RootyAction.AI -> {
                tab = AiTab.CHAT
                speak("The assistant is already open.")
            }
            RootyAction.NEW_CHAT -> {
                job?.cancel()
                activeRequest = null
                streaming = false
                messages = emptyList()
                conversationId = null
                error = null
                speak(action.spoken)
            }
            RootyAction.CLEAR_CHAT -> {
                conversationId?.let { deletedThreadIds += it }
                job?.cancel()
                activeRequest = null
                streaming = false
                conversationId?.let { app.conversations.delete(it) }
                messages = emptyList()
                conversationId = null
                error = null
                speak(action.spoken)
            }
            RootyAction.STOP -> {
                job?.cancel()
                if (app.settings.state.value.rootySpeakReplies) {
                    // The "Stopped." confirmation's own completion resumes the
                    // listener, so do not resume it before that utterance.
                    speaker.stop(resumeListener = false)
                    speak("Stopped.")
                } else {
                    speaker.stop()
                    actionNote = "Stopped."
                }
            }
            RootyAction.COPY_ANSWER -> {
                val answer = messages.lastOrNull { it.role == "assistant" }?.content.orEmpty()
                if (answer.isBlank()) {
                    actionNote = "There is no answer to copy."
                    speak("There is no answer to copy.")
                } else {
                    clipboard.setText(AnnotatedString(answer))
                    actionNote = "Copied the last answer."
                    speak("Copied the answer.")
                }
            }
            RootyAction.READ_ANSWER -> {
                val answer = messages.lastOrNull { it.role == "assistant" }?.content.orEmpty()
                if (answer.isBlank()) {
                    actionNote = "There is no answer to read."
                    speak("There is no answer to read.")
                } else {
                    actionNote = "Reading the last answer aloud."
                    speak(answer)
                }
            }
            RootyAction.REPEAT -> {
                if (lastSpoken.isBlank()) {
                    actionNote = "Nothing to repeat yet."
                    speak("Nothing to repeat yet.")
                } else {
                    actionNote = "Repeating the last answer."
                    speak(lastSpoken)
                }
            }
            RootyAction.STATUS -> {
                val status = rootyStatus()
                actionNote = status
                speak(status)
            }
            RootyAction.HELP -> {
                showActions = true
                actionNote = "Showing all ${RootyAction.entries.size} actions."
                speak(RootyParser.helpText())
            }
            else -> {
                val note = action.spoken.ifBlank { "Done." }
                if (onRootyAction(action)) {
                    actionNote = note
                    speak(note)
                } else {
                    actionNote = "I cannot do that from here."
                    speak("I cannot do that from here.")
                }
            }
        }
    }

    LaunchedEffect(typedAction) {
        val action = typedAction ?: return@LaunchedEffect
        typedAction = null
        runRootyAction(action)
    }
    LaunchedEffect(actionNote) {
        if (actionNote != null) {
            kotlinx.coroutines.delay(8_000)
            actionNote = null
        }
    }

    var handsFree by remember { mutableStateOf(false) }
    var voiceStatus by remember { mutableStateOf("") }
    var lastHeard by remember { mutableStateOf("") }

    val voiceHandler = rememberUpdatedState<(String, Boolean) -> Unit> { text, isFinal ->
        if (!isFinal) {
            lastHeard = text
        } else {
            lastHeard = text
            when (val command = RootyParser.parse(text, requireWake = handsFree)) {
                is RootyCommand.Act -> {
                    voiceStatus = "Heard: $text"
                    runRootyAction(command.action)
                }
                is RootyCommand.Ask -> {
                    if (streaming) {
                        voiceStatus = "Wait for this answer, or say “Hey Rooty, stop”"
                    } else {
                        voiceStatus = "Asking the assistant…"
                        input = command.text
                        send()
                    }
                }
                is RootyCommand.None -> {
                    if (handsFree) voiceStatus = "Say “Hey Rooty” first."
                }
            }
        }
    }
    val listener = remember {
        RootyListener(
            context = context,
            onTranscript = { text, isFinal -> voiceHandler.value(text, isFinal) },
            onStatus = { voiceStatus = it },
            onStopped = { handsFree = false },
        )
    }
    fun startRooty() {
        if (!listener.isAvailable()) {
            handsFree = false
            voiceStatus = "Speech recognition is not available on this device"
            return
        }
        handsFree = listener.setHandsFree(true)
        if (!handsFree) voiceStatus = "Could not start voice recognition"
    }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRooty()
        } else {
            scope.launch {
                snackbarHostState.showSnackbar("Microphone permission is required for Rooty")
            }
        }
    }

    fun toggleVoice() {
        if (handsFree) {
            handsFree = false
            speaker.stop()
            listener.setHandsFree(false)
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startRooty()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    SideEffect {
        speaker.beforeSpeak = { listener.pause("Speaking…") }
        speaker.onDone = {
            if (voiceStatus.startsWith("Speaking")) voiceStatus = ""
            listener.resumeIfHandsFree()
        }
        speaker.onUnavailable = {
            voiceStatus = "Voice isn't available on this device. Android text-to-speech " +
                "is disabled or missing; the answer is still shown above."
        }
    }

    // A screen that is merely backgrounded is not disposed. Pause the mic on
    // ON_STOP and re-arm on ON_START so Rooty can never claim to listen while
    // another app is in front.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> listener.setForeground(false)
                Lifecycle.Event.ON_START -> listener.setForeground(true)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            listener.destroy()
            speaker.shutdownWhenIdle()
        }
    }

    when (tab) {
        AiTab.CHAT -> Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = true,
                    onClick = { menuOpen = true },
                    label = {
                        Text(
                            conversations.firstOrNull { it.id == conversationId }?.title
                                ?: "New conversation",
                            maxLines = 1,
                        )
                    },
                )
                Box {
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("New conversation") },
                            onClick = {
                                menuOpen = false
                                job?.cancel()
                                activeRequest = null
                                streaming = false
                                messages = emptyList()
                                conversationId = null
                                error = null
                            },
                            leadingIcon = {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                            },
                        )
                        conversations.forEach { conversation ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "${conversation.title} · ${conversation.messages.size} msg",
                                        maxLines = 1,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    job?.cancel()
                                    activeRequest = null
                                    streaming = false
                                    conversationId = conversation.id
                                    messages = conversation.messages
                                    error = null
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            deletedThreadIds += conversation.id
                                            if (conversation.id == conversationId) {
                                                job?.cancel()
                                                activeRequest = null
                                                streaming = false
                                                conversationId = null
                                                messages = emptyList()
                                                error = null
                                            }
                                            app.conversations.delete(conversation.id)
                                        },
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete conversation",
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                FilterChip(
                    selected = handsFree,
                    onClick = { toggleVoice() },
                    label = { Text(if (handsFree) "Rooty on" else "Rooty") },
                    leadingIcon = {
                        Icon(
                            imageVector = if (handsFree) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                IconButton(
                    onClick = {
                        val speak = !settings.rootySpeakReplies
                        onUpdate { it.copy(rootySpeakReplies = speak) }
                        if (!speak) speaker.stop()
                        actionNote = if (speak) {
                            "Voice replies on. Rooty reads answers and confirmations."
                        } else {
                            "Voice replies muted."
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (settings.rootySpeakReplies) {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        },
                        contentDescription = if (settings.rootySpeakReplies) {
                            "Mute Rooty's spoken replies"
                        } else {
                            "Speak Rooty's replies aloud"
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = { tab = AiTab.CONFIG },
                    label = { Text("Setup") },
                )
            }

            if (handsFree || voiceStatus.isNotBlank()) {
                Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                    NoteBanner(
                        text = if (handsFree) {
                            "Rooty is listening. Say “Hey Rooty, …”. $voiceStatus"
                        } else {
                            voiceStatus
                        },
                        tone = NoteTone.INFO,
                    )
                }
            }
            if (voiceStatus.startsWith("Speaking")) {
                TextButton(
                    onClick = {
                        speaker.stop()
                        listener.resumeIfHandsFree()
                        voiceStatus = "Speech stopped"
                    },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Stop speaking") }
            }
            actionNote?.let { note ->
                Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                    NoteBanner("Rooty: $note", NoteTone.INFO)
                }
            }
            if (lastHeard.isNotBlank()) {
                Text(
                    text = "Heard: $lastHeard",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                val listState = rememberLazyListState()
                LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
                    if (messages.isNotEmpty()) {
                        listState.animateScrollToItem(messages.lastIndex)
                    }
                }
                if (messages.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Rooty",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Rooty explains logs, diagnostic reports, Android and Quest " +
                                "terminology, and ROOTBEER's own features. The model cannot run " +
                                "commands or change this device; the separate Rooty actions, " +
                                "typed or spoken, only open app screens and start the same root " +
                                "flow you can tap.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        OutlinedButton(onClick = { showActions = true }) {
                            Text("See the ${RootyAction.entries.size} actions")
                        }
                        Spacer(Modifier.height(8.dp))
                        if (!app.aiKeys.hasKey()) {
                            NoteBanner(
                                "Add an API key in Setup before sending a message.",
                                NoteTone.WARN,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 16.dp,
                            vertical = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(messages) { index, message ->
                            MessageBubble(
                                message = message,
                                streaming = streaming && index == messages.lastIndex &&
                                    message.role == "assistant",
                                reasoningChars = reasoningChars,
                                onCopy = {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Response copied")
                                    }
                                },
                                clipboardText = message.content,
                            )
                        }
                    }
                }
            }

            val currentError = error
            if (currentError != null) {
                Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                    NoteBanner(currentError, NoteTone.ERROR)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Ask about a log line, a report, or Android behaviour…") },
                    modifier = Modifier.weight(1f),
                    maxLines = 5,
                )
                Spacer(Modifier.width(8.dp))
                if (streaming) {
                    IconButton(onClick = { job?.cancel() }) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop generating")
                    }
                } else {
                    IconButton(onClick = { send() }, enabled = input.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send")
                    }
                }
            }
        }

        AiTab.CONFIG -> AiConfigScreen(
            app = app,
            settings = settings,
            onUpdate = onUpdate,
            snackbarHostState = snackbarHostState,
            onBackToChat = { tab = AiTab.CHAT },
        )
    }

    if (showActions) {
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text("Rooty actions (${RootyAction.entries.size})") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "Type a phrase in Chat, or turn Rooty on and say “Hey Rooty, …”",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RootyAction.entries.forEach { action ->
                        Column(modifier = Modifier.padding(vertical = 5.dp)) {
                            Text(action.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "“${action.examples.first()}”",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showActions = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun AiConfigScreen(
    app: RootbeerApp,
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    snackbarHostState: SnackbarHostState,
    onBackToChat: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var hasKey by remember { mutableStateOf(app.aiKeys.hasKey()) }
    var hasStoredKey by remember { mutableStateOf(app.aiKeys.hasStoredKey()) }
    var keyInput by remember { mutableStateOf("") }
    var model by remember(settings.aiModel) {
        mutableStateOf(settings.aiModel.ifBlank { DEFAULT_FREE_MODEL })
    }
    var models by remember { mutableStateOf(FREE_MODELS) }
    var refreshing by remember { mutableStateOf(false) }
    var modelNote by remember { mutableStateOf<String?>(null) }
    var prompt by remember(settings.aiSystemPrompt) { mutableStateOf(settings.aiSystemPrompt) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "OpenRouter · free models",
                subtitle = "OpenAI, Groq, Ollama and custom endpoints are disabled in this build.",
                icon = Icons.Rounded.AutoAwesome,
            )
            Text(
                text = AI_BASE_URL,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NoteBanner(
                text = "Only OpenRouter is used. Every model listed below reports zero " +
                    "prompt and completion pricing in OpenRouter's catalogue.",
                tone = NoteTone.INFO,
            )
        }

        BeerCard {
            CardHeader(
                title = "Free models",
                subtitle = "Largest context first. STRONGEST marks the default model.",
            )
            models.forEach { freeModel ->
                ModelRow(
                    model = freeModel,
                    selected = model == freeModel.id,
                    strongest = freeModel.id == DEFAULT_FREE_MODEL,
                    onClick = {
                        model = freeModel.id
                        onUpdate { it.copy(aiModel = freeModel.id) }
                        testResult = null
                    },
                )
            }
            OutlinedButton(
                onClick = {
                    refreshing = true
                    modelNote = null
                    scope.launch {
                        val result = runCatching { AiClient.listFreeModels(app.aiKeys.load()) }
                        refreshing = false
                        result.onSuccess { list ->
                            if (list.isEmpty()) {
                                modelNote = "OpenRouter returned no free text models; " +
                                    "keeping the built-in list."
                            } else {
                                models = list
                                modelNote = "Loaded ${list.size} free models from OpenRouter."
                            }
                        }.onFailure {
                            modelNote = it.message ?: it.javaClass.simpleName
                        }
                    }
                },
                enabled = !refreshing,
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text("Refresh free models")
            }
            modelNote?.let { NoteBanner(it, NoteTone.INFO) }
        }

        BeerCard {
            CardHeader(
                title = "API key",
                subtitle = when {
                    app.aiKeys.hasBuiltInKey() && hasStoredKey ->
                        "A key from this build is active, with your own key on top."
                    app.aiKeys.hasBuiltInKey() ->
                        "The OpenRouter key for this build is active."
                    hasKey -> "A key is stored, encrypted with the Android Keystore."
                    else -> "No key stored. Paste an OpenRouter key below."
                },
            )
            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                label = { Text(if (hasKey) "Replace key" else "Paste key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val ok = app.aiKeys.save(keyInput)
                        hasKey = app.aiKeys.hasKey()
                        hasStoredKey = app.aiKeys.hasStoredKey()
                        keyInput = ""
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                if (ok) "Key stored" else "The Keystore refused to store the key"
                            )
                        }
                    },
                    enabled = keyInput.isNotBlank(),
                ) { Text("Save key") }
                if (hasStoredKey) {
                    TextButton(
                        onClick = {
                            app.aiKeys.clear()
                            hasStoredKey = false
                            hasKey = app.aiKeys.hasKey()
                            scope.launch {
                                snackbarHostState.showSnackbar("Personal key removed")
                            }
                        },
                    ) { Text("Remove") }
                }
            }
            NoteBanner(
                text = "A key is encrypted with the Android Keystore and never included " +
                    "in diagnostic reports. A key compiled into this build is extractable " +
                    "from the APK, so share the APK only with people you trust.",
                tone = NoteTone.INFO,
            )
        }

        BeerCard {
            CardHeader(
                title = "Behaviour",
                subtitle = "Model parameters and the instructions sent with every chat.",
            )
            SettingRow(
                title = "Stream responses",
                description = "Show text as the provider produces it.",
            ) {
                Switch(
                    checked = settings.aiStream,
                    onCheckedChange = { checked -> onUpdate { it.copy(aiStream = checked) } },
                )
            }
            Text(
                text = "Temperature ${"%.2f".format(settings.aiTemperature)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = settings.aiTemperature,
                onValueChange = { value -> onUpdate { it.copy(aiTemperature = value) } },
                valueRange = 0f..1.5f,
                steps = 14,
            )
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                label = { Text("System instructions") },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp),
                maxLines = 8,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        onUpdate {
                            it.copy(
                                aiModel = model.trim().ifBlank { DEFAULT_FREE_MODEL },
                                aiSystemPrompt = prompt,
                            )
                        }
                        scope.launch { snackbarHostState.showSnackbar("AI configuration saved") }
                    },
                ) { Text("Save") }
                OutlinedButton(
                    onClick = {
                        testing = true
                        testResult = null
                        scope.launch {
                            val config = AiConfig(
                                baseUrl = AI_BASE_URL,
                                apiKey = keyInput.ifBlank { app.aiKeys.load() },
                                model = model.trim(),
                                systemPrompt = "You are a connection test.",
                                temperature = 0f,
                                stream = false,
                            )
                            val result = runCatching { AiClient.test(config) }
                            testing = false
                            testOk = result.isSuccess
                            testResult = result.fold(
                                onSuccess = { "Connected. The model replied: ${it.take(80)}" },
                                onFailure = { it.message ?: it.javaClass.simpleName },
                            )
                        }
                    },
                    enabled = !testing,
                ) {
                    if (testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Test connection")
                }
            }
            val result = testResult
            if (result != null) {
                NoteBanner(result, if (testOk) NoteTone.INFO else NoteTone.ERROR)
            }
        }

        BeerCard {
            CardHeader(
                title = "Rooty actions (${RootyAction.entries.size})",
                subtitle = "Type one in Chat, or turn Rooty on and say “Hey Rooty, …”. " +
                    "Listening stops when this screen is closed.",
            )
            RootyAction.entries.forEach { action ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    StatusDot(color = BeerGreen)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(action.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "“Hey Rooty, ${action.examples.first()}”",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            NoteBanner(
                text = "Rooty uses the device's speech-recognition service, so audio handling " +
                    "depends on that service. Replies are read by the system text-to-speech voice. " +
                    "Recognition is not a wake-word service: it listens only while this screen " +
                    "is open and Rooty is on.",
                tone = NoteTone.INFO,
            )
        }

        BeerCard {
            CardHeader(
                title = "What the assistant can and cannot do",
                subtitle = "Enforced by the app, not just by the prompt.",
            )
            CapabilityNote("Explain Android and Quest terminology", true)
            CapabilityNote("Interpret logs and diagnostic reports", true)
            CapabilityNote("Explain ROOTBEER features and settings", true)
            CapabilityNote("Help write documentation", true)
            CapabilityNote("Recognise the 25 Rooty app actions", true)
            CapabilityNote("Run shell commands or let the model change settings", false)
            CapabilityNote("Access root, ADB or your files on the model's behalf", false)
            CapabilityNote("Start root without the on-screen flow confirming it", false)
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onBackToChat) { Text("Back to chat") }
        }

        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun ModelRow(
    model: FreeModel,
    selected: Boolean,
    strongest: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(
            color = if (selected) BeerGreen else MaterialTheme.colorScheme.outline,
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(model.label, style = MaterialTheme.typography.bodyMedium)
                if (strongest) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "STRONGEST",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = "${model.id} · ${formatContext(model.context)} context",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = model.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatContext(tokens: Int): String = when {
    tokens >= 1_000_000 -> "${tokens / 1_000_000}M"
    tokens >= 1_000 -> "${tokens / 1_000}K"
    else -> tokens.toString()
}

@Composable
internal fun CapabilityNote(text: String, allowed: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color = if (allowed) BeerGreen else BeerRed)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    streaming: Boolean,
    reasoningChars: Int,
    onCopy: () -> Unit,
    clipboardText: String,
) {
    val clipboard = LocalClipboardManager.current
    val isUser = message.role == "user"
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 720.dp),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp,
            ),
            color = if (isUser) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                1.dp,
                if (isUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            ),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (message.content.isBlank() && streaming) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (reasoningChars > 0) {
                                "Thinking… $reasoningChars characters of reasoning"
                            } else {
                                "Thinking…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else if (isUser) {
                    Text(message.content, style = MaterialTheme.typography.bodyMedium)
                } else {
                    RenderMarkdown(message.content)
                }
            }
        }
        if (!isUser && message.content.isNotBlank()) {
            Row {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(clipboardText))
                        onCopy()
                    },
                ) {
                    Icon(
                        Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Copy", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun RenderMarkdown(text: String) {
    val blocks = remember(text) { Markdown.parse(text) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(
                    text = inline(block.text),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.SemiBold,
                )
                is MdBlock.Paragraph -> Text(
                    text = inline(block.text),
                    style = MaterialTheme.typography.bodyMedium,
                )
                is MdBlock.Quote -> Text(
                    text = inline(block.text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 10.dp),
                )
                is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    block.items.forEach { item ->
                        Row(verticalAlignment = Alignment.Top) {
                            Text("•", color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(6.dp))
                            Text(inline(item), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                is MdBlock.Code -> CodeBlock(block.language, block.code)
            }
        }
    }
}


@Composable
private fun CodeBlock(language: String, code: String) {
    val clipboard = LocalClipboardManager.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                    RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
                )
                .padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = language.ifBlank { "code" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { clipboard.setText(AnnotatedString(code)) },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = "Copy code",
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Text(
            text = code,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Color(0xFF0B0F0C),
                    RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp),
                )
                .padding(10.dp),
        )
    }
}

private val INLINE_TOKEN = Regex("""(\*\*[^*]+\*\*|`[^`]+`|\*[^*]+\*)""")

@Composable
private fun inline(text: String): AnnotatedString {
    val codeColor = MaterialTheme.colorScheme.primary
    return remember(text, codeColor) {
        buildAnnotatedString {
            var last = 0
            INLINE_TOKEN.findAll(text).forEach { match ->
                if (match.range.first > last) {
                    append(text.substring(last, match.range.first))
                }
                val token = match.value
                when {
                    token.startsWith("**") -> withStyle(
                        SpanStyle(fontWeight = FontWeight.SemiBold)
                    ) { append(token.removeSurrounding("**")) }
                    token.startsWith("`") -> withStyle(
                        SpanStyle(fontFamily = FontFamily.Monospace, color = codeColor)
                    ) { append(token.removeSurrounding("`")) }
                    else -> withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) {
                        append(token.removeSurrounding("*"))
                    }
                }
                last = match.range.last + 1
            }
            if (last < text.length) append(text.substring(last))
        }
    }
}
