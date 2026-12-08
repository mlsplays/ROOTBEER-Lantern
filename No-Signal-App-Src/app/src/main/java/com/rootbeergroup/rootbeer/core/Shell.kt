package com.rootbeergroup.rootbeer.core

import java.util.concurrent.TimeUnit

data class LocalShellResult(
    val output: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
)

/**
 * Runs a command in this app's own process context (uid of the app, SELinux
 * `untrusted_app`).  Used for the read-only device tools: getprop, logcat of
 * our own process, `pm`, and `su` when the user has root.
 *
 * Nothing here retries, hides a failure, or invents output: a caller always
 * gets the real exit code and the real combined stdout/stderr.
 */
object Shell {

    private const val MAX_CHARS = 512 * 1024

    fun run(command: String, timeoutMs: Long = 8_000): LocalShellResult {
        var process: Process? = null
        return try {
            process = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            // The command needs no stdin; closing it stops `cat`-style reads hanging.
            runCatching { process.outputStream.close() }

            val captured = StringBuffer()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        if (captured.length < MAX_CHARS) {
                            captured.append(line).append('\n')
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroy()
                if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly()
                runCatching { process.inputStream.close() }
                reader.join(1_000)
                return LocalShellResult(
                    captured.toString().trim(),
                    exitCode = -1,
                    timedOut = true,
                )
            }
            reader.join(2_000)
            LocalShellResult(captured.toString().trim(), process.exitValue())
        } catch (t: Throwable) {
            runCatching { process?.destroy() }
            LocalShellResult(t.message ?: t.javaClass.simpleName, -1)
        }
    }

    fun readText(path: String, limit: Int = 4096): String? = runCatching {
        val file = java.io.File(path)
        if (!file.isFile || !file.canRead()) return null
        val text = file.inputStream().bufferedReader().use { reader ->
            val buffer = CharArray(limit)
            val read = reader.read(buffer, 0, limit)
            if (read <= 0) "" else String(buffer, 0, read)
        }
        text.trim().ifBlank { null }
    }.getOrNull()
}
