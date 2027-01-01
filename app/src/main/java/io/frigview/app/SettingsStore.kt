package io.frigview.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts with AES-GCM, which also notices when a file was damaged or changed. */
class Sealer(private val key: () -> SecretKey) {
    fun seal(plain: ByteArray): ByteArray {
        // The phone's key store insists on choosing the IV itself.
        val cipher = Cipher.getInstance(AES_GCM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return MAGIC + cipher.iv.size.toByte() + cipher.iv + cipher.doFinal(plain)
    }

    fun open(sealed: ByteArray): ByteArray {
        val ivAt = MAGIC.size + 1
        require(sealed.size > ivAt && sealed.copyOf(MAGIC.size).contentEquals(MAGIC)) { "Not a FrigView settings file" }
        val textAt = ivAt + sealed[MAGIC.size]
        require(textAt in ivAt + 1 until sealed.size) { "Not a FrigView settings file" }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, ivAt, textAt - ivAt))
        return cipher.doFinal(sealed, textAt, sealed.size - textAt)
    }

    companion object {
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val ALIAS = "frigview_settings"
        private val MAGIC = "FVS1".toByteArray(Charsets.US_ASCII)

        /** Uses a key that is made inside the phone's key store and can't be copied out of it. */
        fun forThisPhone() = Sealer {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                generateKey()
            }
        }

        /** What was sealed with this phone's key can't be opened by anyone after this. */
        fun forgetKey() = KeyStore.getInstance("AndroidKeyStore").run {
            load(null)
            deleteEntry(ALIAS)
        }
    }
}

/**
 * The settings on this phone, with every login in them. Always encrypted, with the version before the
 * last save kept as a spare. Files that can't be read are set aside, never overwritten.
 */
class SettingsStore(dir: File, private val sealer: Sealer) {
    /** [settings] is null when there is nothing to load. [problem] is for the user to read. */
    class Loaded(val settings: AppSettings?, val problem: String? = null)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val main = File(dir, "frigview_settings.enc")
    private val spare = File(dir, "frigview_settings.enc.bak")
    private val draft = File(dir, "frigview_settings.enc.tmp")
    private val damaged = File(dir, "frigview_settings.damaged")
    private val damagedSpare = File(dir, "frigview_settings.bak.damaged")

    /** What versions up to 2.3.6 wrote, passwords and all. */
    private val plain = File(dir, "frigview_settings.json")

    /** The key store isn't answering. Saving now would replace good settings with empty ones. */
    @Volatile var locked = false
        private set

    @Synchronized
    fun load(): Loaded {
        locked = false
        var foundDamage = false
        for ((file, keptAs) in listOf(main to damaged, spare to damagedSpare)) {
            if (!file.exists()) continue
            try {
                val settings = read(file)
                plain.delete()
                return Loaded(settings, if (foundDamage) "Your settings were damaged. FrigView went back to the copy before that." else null)
            } catch (e: Exception) {
                // SerializationException is an IllegalArgumentException too. Anything else is the key store's
                // doing, which also reports its own trouble as an IllegalBlockSizeException.
                if (e !is BadPaddingException && e !is IllegalArgumentException) {
                    locked = true
                    return Loaded(null, LOCKED)
                }
                foundDamage = true
                move(file, keptAs)
            }
        }
        if (plain.exists()) return loadPlain()
        return Loaded(null, if (foundDamage) DAMAGED else null)
    }

    private fun loadPlain(): Loaded {
        val text = plain.readText()
        val settings = runCatching { json.decodeFromString<AppSettings>(text) }.getOrElse {
            runCatching {
                damaged.writeBytes(sealer.seal(text.encodeToByteArray()))
                plain.delete()
            }
            return Loaded(null, DAMAGED)
        }
        val moved = save(settings).mapCatching { check(read(main) == settings) }.isSuccess
        if (moved) plain.delete()
        return Loaded(settings, if (moved) null else SAVE_FAILED)
    }

    @Synchronized
    fun save(settings: AppSettings): Result<Unit> = runCatching {
        check(!locked) { "Settings are locked" }
        FileOutputStream(draft).use {
            it.write(sealer.seal(json.encodeToString(settings).encodeToByteArray()))
            it.fd.sync()
        }
        if (main.exists()) move(main, spare)
        move(draft, main)
    }

    private fun read(file: File): AppSettings = json.decodeFromString(sealer.open(file.readBytes()).decodeToString())

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    /**
     * For a key that is gone for good, which happens when Android resets its key store. Sets the locked
     * files aside, so that FrigView can be set up again.
     */
    @Synchronized
    fun startAgain() {
        if (main.exists()) move(main, damaged)
        if (spare.exists()) move(spare, damagedSpare)
        locked = false
    }

    companion object {
        const val LOCKED = "Android isn't giving FrigView the key to your settings. That often passes. If it doesn't, restart the phone. Nothing has been deleted."
        const val SAVE_FAILED = "FrigView couldn't save your settings. Changes will be lost when it closes. Check that the phone has free space."
        private const val DAMAGED = "Your settings were damaged and couldn't be read, so FrigView started again with empty ones. The damaged file was kept."
    }
}
