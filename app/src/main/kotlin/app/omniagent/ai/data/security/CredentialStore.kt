package app.omniagent.ai.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores secrets (API keys, tokens) encrypted with an AES-256-GCM key that lives in the Android Keystore and
 * never leaves it. Only ciphertext is written to app-private storage. Secrets are never logged or shown in full.
 *
 * Limits (also explained in the app): on a rooted device or with a compromised OS, an attacker can use the key
 * while the app runs, so keys can still be extracted. Use provider keys with spending limits and revoke them if a device is lost.
 */
class CredentialStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("omniagent_credentials", Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return gen.generateKey()
    }

    @Synchronized
    fun put(name: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        val packed = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        prefs.edit().putString(name, packed).apply()
    }

    /** Returns null when missing or when the stored value can no longer be decrypted (e.g. the Keystore key was reset). */
    @Synchronized
    fun get(name: String): String? {
        val packed = prefs.getString(name, null) ?: return null
        return try {
            val (iv, ct) = packed.split(":").let { Base64.decode(it[0], Base64.NO_WRAP) to Base64.decode(it[1], Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun has(name: String): Boolean = prefs.contains(name)
    fun remove(name: String) { prefs.edit().remove(name).apply() }
    fun clearAll() { prefs.edit().clear().apply() }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "omniagent_credentials_v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"

        fun providerKey(providerId: String) = "provider.$providerId"
        const val GITHUB_TOKEN = "connector.github.token"
        const val SEARCH_KEY = "connector.web.key"
        fun mcpToken(id: String) = "connector.mcp.$id"

        /** Shows only the last four characters, e.g. "••••••••a1b2". */
        fun mask(secret: String?): String = when {
            secret.isNullOrEmpty() -> "Not set"
            secret.length <= 8 -> "••••••••"
            else -> "••••••••" + secret.takeLast(4)
        }
    }
}
