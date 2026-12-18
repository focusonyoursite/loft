package app.loft.android.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretStore {
    fun saveKey(provider: String, key: String)
    fun readKey(provider: String): String?
    fun deleteKey(provider: String)
    fun hasKey(provider: String): Boolean
}

/**
 * Stores BYOK provider keys encrypted via AndroidKeyStore AES-256-GCM.
 */
class AndroidKeystoreVault(context: Context) : SecretStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun saveKey(provider: String, key: String) {
        val cleanProvider = normalizeProvider(provider)
        val trimmed = key.trim()
        require(trimmed.isNotEmpty()) { "API key cannot be empty." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        require(iv.size == GCM_IV_LENGTH) { "Unexpected GCM IV length." }
        val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(encrypted, 0, payload, iv.size, encrypted.size)
        val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
        prefs.edit().putString(prefKey(cleanProvider), encoded).apply()
        LoftLog.info("key-vault", "Saved encrypted key for provider=$cleanProvider")
    }

    override fun readKey(provider: String): String? {
        val cleanProvider = normalizeProvider(provider)
        val encoded = prefs.getString(prefKey(cleanProvider), null) ?: return null
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= GCM_IV_LENGTH) return null
            val iv = payload.copyOfRange(0, GCM_IV_LENGTH)
            val encrypted = payload.copyOfRange(GCM_IV_LENGTH, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (t: Throwable) {
            LoftLog.warn("key-vault", "Failed to decrypt key for provider=$cleanProvider: ${t.javaClass.simpleName}")
            null
        }
    }

    override fun deleteKey(provider: String) {
        val cleanProvider = normalizeProvider(provider)
        prefs.edit().remove(prefKey(cleanProvider)).apply()
        LoftLog.info("key-vault", "Removed key for provider=$cleanProvider")
    }

    override fun hasKey(provider: String): Boolean = !readKey(provider).isNullOrEmpty()

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun normalizeProvider(provider: String): String {
        val clean = provider.trim().lowercase()
        require(clean.matches(Regex("[a-z0-9_-]{1,32}"))) { "Invalid provider identifier." }
        return clean
    }

    private fun prefKey(provider: String) = "key_$provider"

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "loft_byok_master_key_v1"
        private const val PREFS_NAME = "loft_vault_prefs"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
    }
}
