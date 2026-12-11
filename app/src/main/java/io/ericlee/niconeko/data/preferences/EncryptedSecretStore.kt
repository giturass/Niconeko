package io.ericlee.niconeko.data.preferences

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SecretStore {
    fun read(): String?
    fun write(secret: String?)
}

/**
 * Encrypts small local secrets (such as custom translation API keys) with AES/GCM backed by
 * AndroidKeyStore. Corrupt or undecryptable blobs are cleared rather than crashing startup.
 */
internal class EncryptedSecretStore(
    private val preferences: SharedPreferences,
    private val keyName: String,
    private val aad: ByteArray,
    private val keyProvider: () -> SecretKey = ::secretKey,
) : SecretStore {
    override fun read(): String? {
        val encoded = preferences.getString(keyName, null) ?: return null
        return runCatching {
            val parts = encoded.split('.')
            require(parts.size == 3 && parts[0] == VERSION) { "Unsupported secret storage" }
            val iv = Base64.getDecoder().decode(parts[1])
            require(iv.size == 12) { "Invalid IV" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            String(cipher.doFinal(Base64.getDecoder().decode(parts[2])), Charsets.UTF_8)
        }.onFailure {
            preferences.edit { remove(keyName) }
        }.getOrNull()
    }

    override fun write(secret: String?) {
        val trimmed = secret?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            preferences.edit { remove(keyName) }
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        val blob = "$VERSION.${encoder.encodeToString(cipher.iv)}.${encoder.encodeToString(ciphertext)}"
        preferences.edit { putString(keyName, blob) }
    }

    companion object {
        private const val VERSION = "1"
        private const val KEY_ALIAS = "niconeko_local_secrets_v1"

        @Synchronized
        private fun secretKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build(),
                )
            }.generateKey()
        }
    }
}
