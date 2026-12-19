package app.loft.android.core

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Byte-for-byte compatible with Desktop `app/sync-crypto.js`.
 * Uses PBKDF2-HMAC-SHA256 + AES-256-GCM without `org.json` so JVM unit tests run natively.
 */
object SyncCryptoEnvelope {
    const val VERSION = 1
    const val DEFAULT_ITERATIONS = 200_000
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 1_000_000
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val MAX_ENVELOPE_BYTES = 512 * 1024

    private val rng = SecureRandom()

    fun isEncryptedEnvelope(raw: String): Boolean {
        if (raw.length > MAX_ENVELOPE_BYTES) return false
        return raw.contains("\"alg\":\"AES-256-GCM\"") &&
            raw.contains("\"kdf\":\"PBKDF2-SHA256\"") &&
            raw.contains("\"ct\":\"")
    }

    fun encrypt(
        plaintext: String,
        passphrase: String,
        iterations: Int = DEFAULT_ITERATIONS,
        salt: ByteArray = ByteArray(SALT_BYTES).also { rng.nextBytes(it) },
        iv: ByteArray = ByteArray(IV_BYTES).also { rng.nextBytes(it) },
    ): String {
        require(passphrase.length >= 6) { "Sync-wachtwoord moet minimaal 6 tekens zijn." }
        val key = deriveKey(passphrase, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val sealed = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ct = sealed.copyOfRange(0, sealed.size - 16)
        val tag = sealed.copyOfRange(sealed.size - 16, sealed.size)
        return "{\"v\":$VERSION,\"alg\":\"AES-256-GCM\",\"kdf\":\"PBKDF2-SHA256\",\"iter\":$iterations," +
            "\"salt\":\"${MemorySyncCrypto.toHex(salt)}\",\"iv\":\"${MemorySyncCrypto.toHex(iv)}\"," +
            "\"tag\":\"${MemorySyncCrypto.toHex(tag)}\",\"ct\":\"${MemorySyncCrypto.toHex(ct)}\"}"
    }

    fun decrypt(raw: String, passphrase: String): String {
        require(raw.length <= MAX_ENVELOPE_BYTES) { "Sync-bestand is groter dan 512 KB." }
        require(passphrase.isNotEmpty()) { "Wachtwoord vereist om versleuteld geheugen te openen." }
        val iter = Regex(""""iter"\s*:\s*(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            ?: error("Ongeldige sync-envelope (iter).")
        require(iter in MIN_ITERATIONS..MAX_ITERATIONS) { "Ongeldig KDF-iteratieaantal." }
        val salt = extractHex(raw, "salt")
        val iv = extractHex(raw, "iv")
        val tag = extractHex(raw, "tag")
        val ct = extractHex(raw, "ct")
        require(salt.size == SALT_BYTES && iv.size == IV_BYTES && tag.size == 16) {
            "Beschadigde sync-envelope."
        }
        val key = deriveKey(passphrase, salt, iter)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val combined = ByteArray(ct.size + tag.size)
        System.arraycopy(ct, 0, combined, 0, ct.size)
        System.arraycopy(tag, 0, combined, ct.size, tag.size)
        return String(cipher.doFinal(combined), Charsets.UTF_8)
    }

    fun encodePayload(json: String, passphrase: String): String =
        if (passphrase.isNotBlank()) encrypt(json, passphrase) else json

    fun decodePayload(raw: String, passphrase: String): String =
        if (isEncryptedEnvelope(raw)) decrypt(raw, passphrase) else raw

    private fun extractHex(raw: String, field: String): ByteArray {
        val m = Regex(""""$field"\s*:\s*"([0-9a-fA-F]*)"""").find(raw)
            ?: error("Veld '$field' ontbreekt in sync-envelope.")
        return MemorySyncCrypto.fromHex(m.groupValues[1])
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }
}
