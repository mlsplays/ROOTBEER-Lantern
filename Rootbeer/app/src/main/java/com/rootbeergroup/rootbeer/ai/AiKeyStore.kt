package com.rootbeergroup.rootbeer.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.rootbeergroup.rootbeer.BuildConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The assistant's API key lives in an AES-GCM envelope whose key never leaves the
 * Android Keystore.  No plaintext key is written to preferences or logs.
 *
 * If the Keystore is unavailable the save fails and the UI says so; it never
 * silently falls back to plaintext.
 *
 * A key can also be compiled into the APK from the untracked
 * `local.properties` entry `openrouter.key`. That value is a build-time
 * default: it is never written to preferences and can be overridden from the
 * Setup screen. An embedded key is extractable from the APK, so a build that
 * contains one is a private artifact.
 */
class AiKeyStore(context: Context) {

    private val prefs = context.getSharedPreferences("rootbeer_ai", Context.MODE_PRIVATE)

    /** The key compiled into this APK from local.properties, if any. */
    fun builtInKey(): String? = BuildConfig.OPENROUTER_API_KEY.trim().ifBlank { null }

    fun hasBuiltInKey(): Boolean = builtInKey() != null

    /** True when the user saved a key from the Setup screen. */
    fun hasStoredKey(): Boolean = stored()?.isNotBlank() == true

    fun hasKey(): Boolean = load()?.isNotBlank() == true

    fun save(key: String): Boolean {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            clear()
            return true
        }
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs.edit().putString(KEY_ENVELOPE, payload).apply()
        }.isSuccess
    }

    /** A stored key wins; otherwise the build-time key is used. */
    fun load(): String? = stored()?.ifBlank { null } ?: builtInKey()

    fun clear() {
        prefs.edit().remove(KEY_ENVELOPE).apply()
    }

    private fun stored(): String? = runCatching {
        val payload = prefs.getString(KEY_ENVELOPE, null) ?: return null
        val parts = payload.split(":", limit = 2)
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val data = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrNull()

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "rootbeer_ai_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_ENVELOPE = "key_envelope"
    }
}
