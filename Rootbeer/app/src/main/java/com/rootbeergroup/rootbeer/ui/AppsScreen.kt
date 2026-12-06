package com.rootbeergroup.rootbeer.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.root.RootSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RootApp(
    val label: String,
    val packageName: String,
    val uid: Int,
    val icon: ImageBitmap?,
)

/**
 * Lists every installed user app and lets the user grant or revoke Magisk su
 * access without waiting for the in-headset prompt, which is unreliable in VR.
 */
@Composable
fun AppsScreen(
    app: RootbeerApp,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var apps by remember { mutableStateOf<List<RootApp>>(emptyList()) }
    var policies by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    var loadingApps by remember { mutableStateOf(true) }
    var loadingPolicies by remember { mutableStateOf(true) }
    var busyUid by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    fun refreshPolicies() {
        scope.launch {
            loadingPolicies = true
            app.rootSession.listRootPolicies()
                .onSuccess {
                    policies = it
                    Log.i("RootbeerApps", "loaded ${it.size} su policies")
                    error = null
                }
                .onFailure { error = it.message ?: "Could not read Magisk policies" }
            loadingPolicies = false
        }
    }

    LaunchedEffect(Unit) {
        if (app.adb.state.value !is AdbState.Connected) {
            app.adb.connect()
        }
        loadingApps = true
        apps = withContext(Dispatchers.IO) { loadUserApps(context) }
        Log.i("RootbeerApps", "loaded ${apps.size} user apps")
        loadingApps = false
        refreshPolicies()
    }

    fun applyPolicy(entry: RootApp, newPolicy: Int) {
        scope.launch {
            busyUid = entry.uid
            app.rootSession.setRootPolicy(entry.uid, newPolicy)
                .onSuccess {
                    policies = policies.toMutableMap().apply {
                        if (newPolicy == RootSession.POLICY_ASK) remove(entry.uid)
                        else put(entry.uid, newPolicy)
                    }
                    val what = when (newPolicy) {
                        RootSession.POLICY_ALLOW -> "root granted"
                        RootSession.POLICY_DENY -> "root denied"
                        else -> "set to ask"
                    }
                    snackbarHostState.showSnackbar("${entry.label}: $what")
                }
                .onFailure { snackbarHostState.showSnackbar(it.message ?: "Policy update failed") }
            busyUid = null
        }
    }

    val filtered = remember(apps, query) {
        val needle = query.trim()
        if (needle.isEmpty()) apps
        else apps.filter {
            it.label.contains(needle, ignoreCase = true) ||
                it.packageName.contains(needle, ignoreCase = true) ||
                it.uid.toString() == needle
        }
    }
    val allowed = apps.count { policies[it.uid] == RootSession.POLICY_ALLOW }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionCard(
            title = "Root apps",
            subtitle = "Every installed user app. Grant su here and the app never needs the VR prompt.",
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                placeholder = { Text("Search by name, package or uid") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when {
                        loadingApps -> "Loading apps…"
                        else -> "${filtered.size} of ${apps.size} apps · $allowed allowed"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (loadingPolicies) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                IconButton(onClick = { refreshPolicies() }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh policies")
                }
            }
        }

        error?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, ErrRed.copy(alpha = 0.5f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Magisk policies unavailable",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Root with Magisk, then reopen this screen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (loadingApps) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.packageName }) { entry ->
                    val policy = policies[entry.uid] ?: RootSession.POLICY_ASK
                    AppRow(
                        entry = entry,
                        policy = policy,
                        busy = busyUid == entry.uid,
                        enabled = error == null,
                        onSelect = { applyPolicy(entry, it) },
                    )
                }
                item {
                    Text(
                        text = "Changes apply to new su requests. Reopen an app that is already " +
                            "waiting on a prompt.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppRow(
    entry: RootApp,
    policy: Int,
    busy: Boolean,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(entry)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${entry.packageName} · uid ${entry.uid}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Box {
                    AssistChip(
                        onClick = { menu = true },
                        enabled = enabled,
                        label = { Text(policyLabel(policy)) },
                        leadingIcon = { StatusDot(policyColor(policy)) },
                    )
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Allow") },
                            onClick = {
                                menu = false
                                onSelect(RootSession.POLICY_ALLOW)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Ask every time") },
                            onClick = {
                                menu = false
                                onSelect(RootSession.POLICY_ASK)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Deny") },
                            onClick = {
                                menu = false
                                onSelect(RootSession.POLICY_DENY)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppIcon(entry: RootApp) {
    val icon = entry.icon
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Android,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun policyLabel(policy: Int): String = when (policy) {
    RootSession.POLICY_ALLOW -> "Allowed"
    RootSession.POLICY_DENY -> "Denied"
    RootSession.POLICY_RESTRICT -> "Restricted"
    else -> "Ask"
}

private fun policyColor(policy: Int): Color = when (policy) {
    RootSession.POLICY_ALLOW -> OkGreen
    RootSession.POLICY_DENY -> ErrRed
    RootSession.POLICY_RESTRICT -> WarnAmber
    else -> Color(0xFF8B91A0)
}

private fun loadUserApps(context: Context): List<RootApp> {
    val pm = context.packageManager
    val ownPackage = context.packageName
    @Suppress("DEPRECATION")
    val infos = pm.getInstalledApplications(PackageManager.GET_META_DATA)
    return infos.asSequence()
        .filter { it.packageName != ownPackage }
        .filter { info ->
            val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val updatedSystem = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            !system || updatedSystem
        }
        .map { info ->
            val label = runCatching { pm.getApplicationLabel(info).toString() }
                .getOrDefault(info.packageName)
            val icon = runCatching {
                pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap()
            }.getOrNull()
            RootApp(label, info.packageName, info.uid, icon)
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        .toList()
}
