package io.ericlee.niconeko.data.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SessionStore {
    fun read(): String?
    fun write(session: String)
    fun clear()
}

internal interface CredentialBlobStore {
    fun read(): String?
    fun write(value: String?)
}

internal class EncryptedSessionStore(
    private val blobs: CredentialBlobStore,
    private val key: () -> SecretKey,
) : SessionStore {
    constructor(context: Context) : this(
        object : CredentialBlobStore {
            private val preferences = context.applicationContext.getSharedPreferences("niconeko_account", Context.MODE_PRIVATE)
            override fun read(): String? = preferences.getString("encrypted_session", null)
            override fun write(value: String?) {
                val edit = preferences.edit()
                if (value == null) edit.remove("encrypted_session") else edit.putString("encrypted_session", value)
                if (!edit.commit()) throw IOException("无法保存登录状态，请检查设备存储空间。")
            }
        }, ::accountKey,
    )

    override fun read(): String? {
        val encoded = blobs.read() ?: return null
        val parts = encoded.split('.')
        require(parts.size == 3 && parts[0] == "1") { "Unsupported credential storage" }
        val iv = Base64.getDecoder().decode(parts[1])
        require(iv.size == 12) { "Invalid credential storage" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        cipher.updateAAD(AAD)
        return String(cipher.doFinal(Base64.getDecoder().decode(parts[2])), Charsets.UTF_8)
    }

    override fun write(session: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(AAD)
        val ciphertext = cipher.doFinal(session.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        blobs.write("1.${encoder.encodeToString(cipher.iv)}.${encoder.encodeToString(ciphertext)}")
    }

    override fun clear() = blobs.write(null)

    companion object {
        private val AAD = "io.ericlee.niconeko.user_session.v1".toByteArray(Charsets.UTF_8)
        private const val KEY_ALIAS = "niconeko_account_session_v1"

        @Synchronized private fun accountKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build())
            }.generateKey()
        }
    }
}
