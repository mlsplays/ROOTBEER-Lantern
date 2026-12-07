package com.rootbeergroup.rootbeer.root

/**
 * Payload scripts are executable text. A CRLF checkout turns the shebang into
 * `#!/system/bin/sh\r`, which the kernel reports as "No such file or directory"
 * when the root child execs it. Normalize at staging time so the APK works no
 * matter which host checked the repository out.
 */
internal object PayloadText {

    fun isScript(name: String): Boolean = name.endsWith(".sh", ignoreCase = true)

    fun normalizeScript(text: String): String = text.replace("\r", "")
}
