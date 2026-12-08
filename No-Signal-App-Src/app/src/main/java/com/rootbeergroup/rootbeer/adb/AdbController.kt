package com.rootbeergroup.rootbeer.adb

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.android.AdbMdns
import com.rootbeergroup.rootbeer.data.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

sealed interface AdbState {
    data object Disconnected : AdbState
    data object Connecting : AdbState
    data object Unauthorized : AdbState
    data object NeedsPairing : AdbState
    data class Connected(
        val host: String,
        val port: Int,
        val shellUid: Int,
        val via: String = "wireless ADB",
    ) : AdbState
    data class Error(val message: String) : AdbState
}

data class ShellResult(val output: String, val exitCode: Int = 0)

/**
 * A minimal on-device ADB client. It talks to adbd over TCP, using Android's
 * Wireless Debugging (TLS) when available and the legacy `adb tcpip` port as a
 * fallback. Pairing uses the 6-digit code from the headset's Wireless Debugging
 * dialog; the pairing and connect ports are discovered over mDNS.
 */
class AdbController(context: Context, private val settings: SettingsStore) {
    private val appContext = context.applicationContext
    private val keyStore = AdbKeyStore(File(context.filesDir, "adb"))
    private val connectMutex = Mutex()

    private val _state = MutableStateFlow<AdbState>(AdbState.Disconnected)
    val state: StateFlow<AdbState> = _state.asStateFlow()

    @Volatile
    private var manager: RootbeerAdbManager? = null

    val isConnected: Boolean
        get() = manager?.isConnected == true && _state.value is AdbState.Connected

    init {
        // Pairing needs TLS 1.3 keying-material export. libadb can only do
        // that through the public Conscrypt API on builds where the platform
        // copy is hidden, so verify the bundled provider actually loads.
        val conscrypt = runCatching {
            val provider = Class.forName("org.conscrypt.OpenSSLProvider")
                .getDeclaredConstructor().newInstance() as java.security.Provider
            javax.net.ssl.SSLContext.getInstance("TLSv1.3", provider)
        }
        Log.i(
            TAG,
            if (conscrypt.isSuccess) "Bundled Conscrypt loaded (TLS 1.3 pairing ready)"
            else "Bundled Conscrypt failed: ${conscrypt.exceptionOrNull()?.javaClass?.simpleName}",
        )
        // libadb's fallback path reflects into this hidden platform method.
        // It is blocked on HorizonOS, which is why pairing used to fail.
        val platformExport = runCatching {
            Class.forName("com.android.org.conscrypt.Conscrypt").getMethod(
                "exportKeyingMaterial",
                javax.net.ssl.SSLSocket::class.java,
                String::class.java,
                ByteArray::class.java,
                Integer.TYPE,
            )
        }.isSuccess
        Log.i(TAG, "Platform Conscrypt exportKeyingMaterial accessible=$platformExport")
    }

    suspend fun connect(
        host: String = settings.state.value.adbHost,
        port: Int = settings.state.value.adbPort,
        useMdns: Boolean = settings.state.value.useMdns,
        force: Boolean = false,
    ): AdbState = connectMutex.withLock {
        val current = _state.value
        if (!force && current is AdbState.Connected && manager?.isConnected == true) {
            return current
        }
        disconnectInternal()
        _state.value = AdbState.Connecting
        withContext(Dispatchers.IO) {
            try {
                val identity = keyStore.loadOrCreate()
                Log.i(TAG, "ADB identity ready (${identity.privateKey.algorithm}/${identity.certificate.publicKey.algorithm})")

                val attempts = ArrayList<Pair<String, suspend (RootbeerAdbManager) -> Boolean>>()
                if (useMdns) {
                    // We run on the same device as adbd, so connect over
                    // loopback. This still uses mDNS to learn adbd's random
                    // port, but cannot accidentally pick up another Android
                    // device that is advertising ADB on the same network.
                    val tlsPorts = discoverPorts(AdbMdns.SERVICE_TYPE_TLS_CONNECT, 6_000L)
                    val legacyPorts = discoverPorts(AdbMdns.SERVICE_TYPE_ADB, 4_000L)
                    for (p in (tlsPorts + legacyPorts).distinct()) {
                        attempts += "mDNS/loopback:$p" to { m -> m.connect(LOOPBACK, p) }
                    }
                    // Fall back to libadb's own mDNS resolver (LAN address).
                    attempts += "mDNS" to { m -> m.autoConnect(appContext, 6_000L) }
                }
                if (host.isNotBlank() && port in 1..65535) {
                    attempts += "$host:$port" to { m -> m.connect(host, port) }
                }

                var lastError: Exception? = null
                for ((label, attempt) in attempts) {
                    val m = newManager(identity)
                    m.setHostAddress(host)
                    try {
                        Log.i(TAG, "Connecting via $label")
                        val ok = attempt(m)
                        Log.i(TAG, "$label returned $ok (isConnected=${m.isConnected})")
                        if (ok && m.isConnected) {
                            val uid = probeShellUid(m)
                            if (uid >= 0) {
                                manager = m
                                Log.i(TAG, "ADB connected via $label as uid $uid")
                                _state.value = AdbState.Connected(host, port, uid, label)
                                return@withContext _state.value
                            }
                            Log.w(TAG, "$label connected but the shell probe failed")
                        }
                    } catch (e: AdbAuthenticationFailedException) {
                        Log.w(TAG, "$label authorization failed", e)
                        runCatching { m.disconnect() }
                        _state.value = AdbState.Unauthorized
                        return@withContext _state.value
                    } catch (e: AdbPairingRequiredException) {
                        Log.w(TAG, "$label needs pairing", e)
                        runCatching { m.disconnect() }
                        _state.value = AdbState.NeedsPairing
                        return@withContext _state.value
                    } catch (e: Exception) {
                        Log.w(TAG, "$label failed", e)
                        lastError = e
                    } finally {
                        if (manager !== m) runCatching { m.disconnect() }
                    }
                }

                if (lastError is AdbAuthenticationFailedException) {
                    _state.value = AdbState.Unauthorized
                } else if (lastError is AdbPairingRequiredException) {
                    _state.value = AdbState.NeedsPairing
                } else {
                    _state.value = AdbState.Error(
                        humanize(lastError, host, port)
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "ADB connect failed", e)
                _state.value = AdbState.Error(humanize(e, host, port))
            }
            _state.value
        }
    }

    /**
     * Real Android Wireless Debugging pairing. The user taps "Pair device with
     * pairing code" in the headset and enters the 6-digit code here. The pairing
     * port is discovered with mDNS unless [pairingPort] is supplied.
     */
    suspend fun pairWithCode(code: String, pairingPort: Int? = null): AdbState {
        val trimmed = code.trim()
        if (trimmed.length < 6) {
            return AdbState.Error("Enter the 6-digit pairing code shown in the headset.").also {
                _state.value = it
            }
        }

        val pairResult = connectMutex.withLock {
            disconnectInternal()
            _state.value = AdbState.Connecting
            withContext(Dispatchers.IO) {
                try {
                    val identity = keyStore.loadOrCreate()

                    val ports: List<Int> = if (pairingPort != null) {
                        listOf(pairingPort)
                    } else {
                        Log.i(TAG, "Looking for the Wireless Debugging pairing service…")
                        discoverPorts(AdbMdns.SERVICE_TYPE_TLS_PAIRING, 12_000L)
                    }

                    if (ports.none { it in 1..65535 }) {
                        _state.value = AdbState.Error(
                            "Pairing service not found. Turn on Wireless debugging (not just " +
                                "the pairing dialog), then tap “Pair device with pairing code” " +
                                "and try again."
                        )
                        return@withContext _state.value
                    }

                    Log.i(TAG, "Pairing service ports: $ports")
                    var paired = false
                    var lastError: Exception? = null
                    for (p in ports) {
                        if (p !in 1..65535) continue
                        val m = newManager(identity)
                        try {
                            // The pairing server is adbd on this same device.
                            Log.i(TAG, "Pairing via loopback:$p")
                            m.pair(LOOPBACK, p, trimmed)
                            paired = true
                            Log.i(TAG, "Pairing succeeded on port $p")
                            break
                        } catch (e: Exception) {
                            lastError = e
                            Log.w(TAG, "Pairing attempt on loopback:$p failed", e)
                            // A refused/unreachable loopback port may belong to
                            // a stale advertisement; try the next one. Once a
                            // server answers, trying another port would only
                            // burn the single valid pairing code.
                            if (!isUnreachable(e)) break
                        } finally {
                            runCatching { m.disconnect() }
                        }
                    }

                    if (!paired) {
                        _state.value = AdbState.Error(
                            "Pairing failed: ${describe(lastError)}. Keep the headset's " +
                                "pairing dialog open and enter exactly the 6 digits it shows."
                        )
                        return@withContext _state.value
                    }
                    // connect() below will pick up the freshly paired identity.
                    _state.value = AdbState.Connecting
                    _state.value
                } catch (e: Exception) {
                    Log.w(TAG, "Pairing failed", e)
                    _state.value = AdbState.Error(
                        "Pairing failed: ${describe(e)}. Keep the headset's pairing dialog " +
                            "open and enter exactly the 6 digits it shows."
                    )
                    _state.value
                }
            }
        }

        if (pairResult is AdbState.Error) return pairResult
        return connect()
    }

    /**
     * Collects the ports advertised for an mDNS ADB service. The address is
     * intentionally ignored: Rootbeer runs on the headset itself, so adbd is
     * always reachable over loopback. Using the LAN address risks connecting
     * to a different Android device that advertises the same service.
     */
    private suspend fun discoverPorts(serviceType: String, timeoutMs: Long): List<Int> =
        withTimeoutOrNull(timeoutMs) {
            val ports = CopyOnWriteArraySet<Int>()
            val discovered = CompletableDeferred<Unit>()
            val mdns = AdbMdns(appContext, serviceType) { _, port ->
                if (port in 1..65535) {
                    ports += port
                    if (!discovered.isCompleted) discovered.complete(Unit)
                }
            }
            try {
                mdns.start()
                discovered.await()
            } finally {
                runCatching { mdns.stop() }
            }
            Log.i(TAG, "mDNS $serviceType ports=$ports")
            ports.toList()
        } ?: run {
            Log.i(TAG, "mDNS $serviceType not found within ${timeoutMs}ms")
            emptyList()
        }

    private fun isUnreachable(e: Exception): Boolean {
        if (e is java.net.ConnectException || e is java.net.NoRouteToHostException) return true
        val m = e.message.orEmpty()
        return m.contains("refused", true) || m.contains("unreachable", true) ||
            m.contains("timed out", true)
    }

    private fun describe(e: Exception?): String {
        if (e == null) return "no pairing service answered"
        val message = e.message?.takeIf { it.isNotBlank() }
        return if (message == null) e.javaClass.simpleName
        else "${e.javaClass.simpleName}: $message"
    }

    /**
     * libadb caches its SSLContext (and therefore the first ADB key pair) in a
     * static field. Drop it when the identity is discarded so a re-pair uses
     * the newly generated key instead of the forgotten one.
     */
    private fun resetLibadbSslCache() {
        runCatching {
            val cls = Class.forName("io.github.muntashirakon.adb.SslUtils")
            val field = cls.getDeclaredField("sslContext")
            field.isAccessible = true
            field.set(null, null)
        }.onFailure { Log.w(TAG, "Could not reset libadb TLS cache", it) }
    }

    suspend fun disconnect() = connectMutex.withLock { disconnectInternal() }

    suspend fun forgetIdentity() {
        connectMutex.withLock {
            disconnectInternal()
            keyStore.forget()
            resetLibadbSslCache()
        }
    }

    suspend fun shell(
        command: String,
        timeoutMs: Long = 30_000L,
        onLine: (String) -> Unit = {},
    ): ShellResult =
        withContext(Dispatchers.IO) {
            val m = activeManager()
            Log.d(TAG, "shell: $command")
            val marker = "__ROOTBEER_DONE__"
            val openTimeoutMs = minOf(timeoutMs, 15_000L).coerceAtLeast(5_000L)
            val stream = withTimeout(openTimeoutMs) {
                runInterruptible(Dispatchers.IO) {
                    m.openStream("shell:$command; echo $marker:\$?")
                }
            }
            val text = try {
                readUntilSuspend(stream, timeoutMs, marker)
            } finally {
                runCatching { stream.close() }
            }
            val markerIdx = text.indexOf(marker)
            val output: String
            val exitCode: Int
            if (markerIdx >= 0) {
                output = text.substring(0, markerIdx)
                val after = text.substring(markerIdx + marker.length)
                exitCode = Regex("^:(-?\\d+)").find(after)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            } else {
                output = text
                exitCode = -1
            }
            output.lineSequence().forEach { line -> if (line.isNotEmpty()) onLine(line) }
            ShellResult(output, exitCode)
        }

    suspend fun push(local: File, remotePath: String) = withContext(Dispatchers.IO) {
        val m = activeManager()
        val size = local.length()
        // Never open the final path for writing. `adb push` of a payload that is
        // currently executing (`timer` from a previous run that is parked on
        // purpose) fails with ETXTBSY ("Text file busy"). Write a sibling
        // instead, then rename it over the target: rename(2) replaces the
        // directory entry atomically and the running process keeps its old
        // inode, so a parked exploit is never killed or corrupted.
        val temp = "$remotePath.part"
        Log.d(TAG, "push: $remotePath ($size bytes) via $temp")
        var last: Exception? = null

        // `head -c <size>` reads exactly the bytes we stream over the shell's
        // stdin, so the command terminates without an out-of-band EOF. A
        // watchdog closes the stream if the blocking write stalls, which the
        // old code could do forever; the size check then catches short writes.
        for (attempt in 1..PUSH_ATTEMPTS) {
            try {
                shellPush(m, local, temp, size, PUSH_TIMEOUT_MS)
                val written = remoteSize(temp)
                if (written != size) {
                    throw IOException("push $temp wrote ${written ?: "?"} of $size bytes")
                }
                val moved = shell(
                    "mv -f ${shQuote(temp)} ${shQuote(remotePath)} 2>&1; echo __rb_mv__=\$?"
                ).output
                if (!moved.contains("__rb_mv__=0")) {
                    throw IOException("push $remotePath could not replace the target: ${moved.trim()}")
                }
                Log.d(TAG, "push: $remotePath ok ($written bytes)")
                return@withContext
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                Log.w(TAG, "push attempt $attempt failed", e)
                runCatching { shell("rm -f ${shQuote(temp)}") }
                if (attempt < PUSH_ATTEMPTS) kotlinx.coroutines.delay(700L)
            }
        }
        throw IOException(
            "push $remotePath failed after $PUSH_ATTEMPTS attempts: " +
                "${last?.message ?: last?.javaClass?.simpleName ?: "unknown"}",
            last,
        )
    }

    private fun shellPush(
        m: RootbeerAdbManager,
        local: File,
        remotePath: String,
        size: Long,
        timeoutMs: Long,
    ) {
        val marker = "__ROOTBEER_PUSH_DONE__"
        val stream = m.openStream("shell:head -c $size > ${shQuote(remotePath)}; echo $marker rc=\$?")
        val watchdog = Thread({
            try {
                Thread.sleep(timeoutMs)
            } catch (_: InterruptedException) {
                return@Thread
            }
            Log.w(TAG, "push watchdog: closing stalled stream for $remotePath")
            runCatching { stream.close() }
        }, "rootbeer-push-watchdog")
        watchdog.isDaemon = true
        watchdog.start()
        try {
            val out = stream.openOutputStream()
            local.inputStream().use { file ->
                val buffer = ByteArray(32 * 1024)
                var sent = 0L
                while (true) {
                    val read = file.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    out.flush()
                    sent += read
                }
                Log.d(TAG, "push: sent $sent bytes")
            }
            val result = readUntil(stream, 60_000, marker)
            if (!result.contains("rc=0")) {
                throw IOException("push $remotePath failed: ${result.trim()}")
            }
        } finally {
            watchdog.interrupt()
            runCatching { stream.close() }
        }
    }

    private suspend fun remoteSize(path: String): Long? = runCatching {
        val q = shQuote(path)
        shell("stat -c %s $q 2>/dev/null || wc -c < $q").output
            .lineSequence()
            .mapNotNull { it.trim().toLongOrNull() }
            .firstOrNull()
    }.getOrNull()

    private fun shQuote(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    suspend fun refresh() {
        val current = _state.value
        if (current !is AdbState.Connected) return
        val probed = manager ?: return
        val ok = runCatching { shell("id").output.contains("uid=") }.getOrDefault(false)
        if (!ok) {
            connectMutex.withLock {
                if (manager === probed) {
                    disconnectInternal()
                    _state.value = AdbState.Disconnected
                }
            }
        }
    }

    private fun newManager(identity: AdbIdentity): RootbeerAdbManager =
        RootbeerAdbManager(identity, "rootbeer@${Build.DEVICE.ifBlank { "quest" }}").apply {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(30, TimeUnit.SECONDS)
            setThrowOnUnauthorised(true)
        }

    private fun activeManager(): RootbeerAdbManager {
        val m = manager
        if (m == null || !m.isConnected) {
            _state.value = AdbState.Disconnected
            throw IOException("Wireless ADB is not connected")
        }
        return m
    }

    private fun disconnectInternal() {
        runCatching { manager?.disconnect() }
        manager = null
        if (_state.value !is AdbState.Connecting) {
            _state.value = AdbState.Disconnected
        }
    }

    private suspend fun probeShellUid(m: RootbeerAdbManager): Int {
        val started = android.os.SystemClock.elapsedRealtime()
        val marker = "__ROOTBEER_UID__"
        return try {
            Log.i(TAG, "probe: opening shell:id")
            val stream = withTimeout(15_000) {
                runInterruptible(Dispatchers.IO) { m.openStream("shell:id; echo $marker") }
            }
            Log.i(TAG, "probe: stream opened after ${android.os.SystemClock.elapsedRealtime() - started}ms")
            val text = try {
                readUntilSuspend(stream, 8_000, marker)
            } finally {
                runCatching { stream.close() }
            }
            Log.i(TAG, "probe: id output=${text.trim()}")
            Regex("uid=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: -1
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            Log.w(TAG, "probe timed out after ${android.os.SystemClock.elapsedRealtime() - started}ms", e)
            -1
        } catch (e: Exception) {
            Log.w(TAG, "probe failed after ${android.os.SystemClock.elapsedRealtime() - started}ms", e)
            -1
        }
    }

    private suspend fun readUntilSuspend(
        stream: io.github.muntashirakon.adb.AdbStream,
        timeoutMs: Long,
        marker: String,
    ): String {
        val input = stream.openInputStream()
        val out = StringBuilder()
        val buffer = ByteArray(4096)
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            coroutineContext.ensureActive()
            val available = runCatching { input.available() }.getOrElse { -1 }
            if (available < 0) break
            if (available > 0) {
                val read = input.read(buffer, 0, minOf(available, buffer.size))
                if (read < 0) break
                out.append(String(buffer, 0, read))
                val idx = out.indexOf(marker)
                if (idx >= 0 && out.indexOf('\n', idx) >= 0) break
            } else {
                if (stream.isClosed) break
                delay(10)
            }
        }
        return out.toString()
    }

    private fun readUntil(stream: io.github.muntashirakon.adb.AdbStream, timeoutMs: Long, marker: String): String {
        val input = stream.openInputStream()
        val out = StringBuilder()
        val buffer = ByteArray(4096)
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val available = runCatching { input.available() }.getOrElse { -1 }
            if (available < 0) break
            if (available > 0) {
                val read = input.read(buffer, 0, minOf(available, buffer.size))
                if (read < 0) break
                out.append(String(buffer, 0, read))
                if (out.contains(marker)) break
            } else {
                if (stream.isClosed) break
                Thread.sleep(10)
            }
        }
        return out.toString()
    }

    private fun humanize(e: Exception?, host: String, port: Int): String {
        if (e == null) {
            return "No wireless ADB service found. Enable Wireless debugging in the headset, then pair."
        }
        val m = e.message.orEmpty()
        return when {
            m.contains("refused", true) ->
                "Nothing is listening on $host:$port. Pair with Wireless debugging (or enable `adb tcpip 5555`) and retry."
            m.contains("timed out", true) || m.contains("timeout", true) ->
                "Timed out. If the headset is showing a debugging prompt, accept it and tap Connect again."
            m.contains("failed to connect", true) || m.contains("unreachable", true) ->
                "Could not reach $host:$port."
            m.isBlank() -> e.javaClass.simpleName
            else -> m
        }
    }

    private class RootbeerAdbManager(
        private val identity: AdbIdentity,
        private val name: String,
    ) : AbsAdbConnectionManager() {
        override fun getPrivateKey(): PrivateKey = identity.privateKey
        override fun getCertificate(): Certificate = identity.certificate
        override fun getDeviceName(): String = name
    }

    companion object {
        private const val TAG = "RootbeerAdb"
        private const val LOOPBACK = "127.0.0.1"
        private const val PUSH_TIMEOUT_MS = 180_000L
        private const val PUSH_ATTEMPTS = 3
    }
}
