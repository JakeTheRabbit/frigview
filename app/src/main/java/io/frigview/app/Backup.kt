package io.frigview.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Settings in a file that only opens with a password: AES-256-GCM, with the key made from the password by
 * PBKDF2. GCM also notices any change to the file. There is no way in without the password.
 */
object Backup {
    const val MIN_PASSWORD = 10

    /** What OWASP advises for PBKDF2 with SHA-256. Kept in the file, so it can go up later. */
    private const val ITERATIONS = 600_000
    private const val VERSION = 1
    private const val WRONG = "Wrong password, or the backup is damaged"

    @Serializable
    private class Sealed(
        @SerialName("frigviewBackup") val version: Int,
        val iterations: Int = 0,
        val salt: String = "",
        val iv: String = "",
        val data: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun isOne(raw: String): Boolean =
        runCatching { "frigviewBackup" in json.parseToJsonElement(raw.trim()) as JsonObject }.getOrDefault(false)

    fun lock(config: String, password: String): String {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val data = cipher(Cipher.ENCRYPT_MODE, password, salt, iv, ITERATIONS).doFinal(config.encodeToByteArray())
        val text = Base64.getEncoder()
        return json.encodeToString(Sealed(VERSION, ITERATIONS, text.encodeToString(salt), text.encodeToString(iv), text.encodeToString(data)))
    }

    /** The config inside, or [BadConfig]. */
    fun unlock(raw: String, password: String): String {
        val file = try {
            json.decodeFromString<Sealed>(raw.trim())
        } catch (_: IllegalArgumentException) {
            throw BadConfig(WRONG)
        }
        if (file.version > VERSION) throw BadConfig("This backup was made by a newer FrigView. Update the app first")
        return try {
            val from = Base64.getDecoder()
            val salt = from.decode(file.salt)
            val iv = from.decode(file.iv)
            // A file can ask for anything, such as an hour of work.
            require(file.iterations in 100_000..5_000_000 && salt.size in 16..64 && iv.size == 12)
            cipher(Cipher.DECRYPT_MODE, password, salt, iv, file.iterations).doFinal(from.decode(file.data)).decodeToString()
        } catch (_: GeneralSecurityException) {
            throw BadConfig(WRONG)
        } catch (_: IllegalArgumentException) {
            throw BadConfig(WRONG)
        }
    }

    private fun cipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray, iterations: Int): Cipher {
        // The same accented letter can be typed in two ways, depending on the keyboard.
        val spec = PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, iterations, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
    }
}
