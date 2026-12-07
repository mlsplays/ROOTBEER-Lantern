package com.rootbeergroup.rootbeer.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.data.AI_PROVIDERS
import com.rootbeergroup.rootbeer.ai.AiClient
import com.rootbeergroup.rootbeer.ai.AiConfig
import com.rootbeergroup.rootbeer.ai.ChatMessage
import com.rootbeergroup.rootbeer.ai.Conversation
import com.rootbeergroup.rootbeer.ai.MdBlock
import com.rootbeergroup.rootbeer.ai.Markdown
import com.rootbeergroup.rootbeer.data.AppSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class AiTab(val label: String) { CHAT("Chat"), CONFIG("Configuration") }

@Composable
fun AiScreen(
    app: RootbeerApp,
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    val conversations by app.conversations.state.collectAsState()
    var tab by remember { mutableStateOf(AiTab.CHAT) }
    var conversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var input by remember { mutableStateOf("") }
    var streaming by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var activeRequest by remember { mutableStateOf<Any?>(null) }
    var menuOpen by remember { mutableStateOf(false) }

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
        if (prompt.isEmpty() || streaming) return
        input = ""
        error = null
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
                val config = AiConfig(
                    baseUrl = settings.aiBaseUrl,
                    apiKey = app.aiKeys.load(),
                    model = settings.aiModel,
                    systemPrompt = settings.aiSystemPrompt,
                    temperature = settings.aiTemperature,
                    stream = settings.aiStream,
                )
                val full = AiClient.send(config, history) { delta ->
                    buffer.append(delta)
                    val updated = messages.toMutableList()
                    if (index in updated.indices) {
                        updated[index] = ChatMessage("assistant", buffer.toString())
                        messages = updated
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
                persist(finalMessages, threadId)
                if (activeRequest === request) {
                    activeRequest = null
                    conversationId = threadId
                    messages = finalMessages
                }
                streaming = false
            }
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
                                    conversationId = conversation.id
                                    messages = conversation.messages
                                    error = null
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            app.conversations.delete(conversation.id)
                                            if (conversation.id == conversationId) {
                                                conversationId = null
                                                messages = emptyList()
                                            }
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
                    selected = false,
                    onClick = { tab = AiTab.CONFIG },
                    label = { Text("Setup") },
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
                            "ROOTBEER assistant",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Explain logs, diagnostic reports, Android and Quest " +
                                "terminology, and ROOTBEER's own features. It cannot run " +
                                "commands or change this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        if (!app.aiKeys.hasKey() && settings.aiBaseUrl.contains("openai")) {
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
                        Icon(Icons.Rounded.Send, contentDescription = "Send")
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
    var keyInput by remember { mutableStateOf("") }
    var base by remember(settings.aiBaseUrl) { mutableStateOf(settings.aiBaseUrl) }
    var model by remember(settings.aiModel) { mutableStateOf(settings.aiModel) }
    var prompt by remember(settings.aiSystemPrompt) { mutableStateOf(settings.aiSystemPrompt) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "AI provider",
                subtitle = "Any OpenAI-compatible chat-completions endpoint.",
                icon = Icons.Rounded.AutoAwesome,
            )
            AI_PROVIDERS.forEach { provider ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            base = provider.baseUrl
                            if (provider.modelHint.isNotBlank()) model = provider.modelHint
                            testResult = null
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(
                        color = if (base == provider.baseUrl) BeerGreen
                        else MaterialTheme.colorScheme.outline,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(provider.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            provider.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            OutlinedTextField(
                value = base,
                onValueChange = { base = it },
                label = { Text("Base URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        BeerCard {
            CardHeader(
                title = "API key",
                subtitle = if (hasKey) "A key is stored, encrypted with the Android Keystore."
                else "No key stored.",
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
                        keyInput = ""
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                if (ok) "Key stored" else "The Keystore refused to store the key"
                            )
                        }
                    },
                    enabled = keyInput.isNotBlank(),
                ) { Text("Save key") }
                if (hasKey) {
                    TextButton(
                        onClick = {
                            app.aiKeys.clear()
                            hasKey = false
                            scope.launch { snackbarHostState.showSnackbar("Key removed") }
                        },
                    ) { Text("Remove") }
                }
            }
            NoteBanner(
                text = "The key is never written in plaintext and never included in " +
                    "diagnostic reports. Requests go directly from this device to the " +
                    "endpoint above.",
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
                                aiBaseUrl = base.trim(),
                                aiModel = model.trim(),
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
                                baseUrl = base.trim(),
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
                title = "What the assistant can and cannot do",
                subtitle = "Enforced by the app, not just by the prompt.",
            )
            CapabilityNote("Explain Android and Quest terminology", true)
            CapabilityNote("Interpret logs and diagnostic reports", true)
            CapabilityNote("Explain ROOTBEER features and settings", true)
            CapabilityNote("Help write documentation", true)
            CapabilityNote("Run commands or change device settings", false)
            CapabilityNote("Access root, ADB or your files", false)
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onBackToChat) { Text("Back to chat") }
        }

        Spacer(Modifier.size(16.dp))
    }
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
                        Text("Thinking…", style = MaterialTheme.typography.bodySmall)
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
