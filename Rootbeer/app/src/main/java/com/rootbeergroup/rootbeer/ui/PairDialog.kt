package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.adb.AdbState
import kotlinx.coroutines.launch

/**
 * The one wireless-debugging pairing flow, shared by Home and Root so the
 * "easy connect" path is identical everywhere.
 */
@Composable
fun PairDialog(
    key: Int,
    onDismiss: () -> Unit,
    onPair: suspend (code: String, pairingPort: Int?) -> AdbState,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    var code by remember(key) { mutableStateOf("") }
    var portText by remember(key) { mutableStateOf("") }
    var busy by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Pair wireless ADB") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "1. Put on the headset and open Settings → Developer → Wireless debugging.\n" +
                        "2. Tap “Pair device with pairing code”.\n" +
                        "3. Type the 6-digit code here. The pairing port is detected automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { value ->
                        if (value.length <= 6) code = value.filter { it.isDigit() }
                    },
                    label = { Text("Pairing code") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { value ->
                        if (value.length <= 5) portText = value.filter { it.isDigit() }
                    },
                    label = { Text("Pairing port (optional)") },
                    placeholder = { Text("auto-discover") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Pairing…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = ErrRed)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = code.length >= 6 && !busy,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        when (val result = onPair(code, portText.toIntOrNull())) {
                            is AdbState.Error -> error = result.message
                            AdbState.NeedsPairing, AdbState.Unauthorized ->
                                error = "The headset did not accept the code. Check that the pairing dialog is still open."
                            is AdbState.Connected -> {
                                busy = false
                                onDismiss()
                                snackbarHostState.showSnackbar("Paired · ADB connected via ${result.via}")
                            }
                            else -> error =
                                "Pairing finished, but ADB is not connected yet. Tap Connect."
                        }
                        busy = false
                    }
                },
            ) {
                Text("Pair & connect")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}
