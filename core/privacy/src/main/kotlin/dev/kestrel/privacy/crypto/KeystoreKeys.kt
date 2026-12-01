package dev.kestrel.privacy.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** AES-256 keys that never leave Android Keystore (design spec, section 13.4). */
object KeystoreKeys {
    /** Encrypts logs and settings. */
    const val DATA_KEY = "kestrel.data"

    /** Encrypts the providers' credentials (design spec, section 10.7). */
    const val CREDENTIALS_KEY = "kestrel.credentials"

    /** Encrypts the past conversations; "delete history" erases it (design 9.1 and 9.7 of sub-project 7). */
    const val CONVERSATIONS_KEY = "kestrel.conversations"

    /** Encrypts the store of customizations; "Delete all customizations" erases it (main spec 22.3.2 and 22.3.8; plan 8C). */
    const val CUSTOMIZATIONS_KEY = "kestrel.customizations"

    /**
     * The key of an evaluation session's settings (main spec 22.9.1), which a debug build alone makes, and which only the
     * session's close erases, as the owner's settings keep a key of their own (spec 22.3.2).
     */
    fun evaluationSettingsKey(session: String): String = "$EVALUATION_PREFIX$session.settings"

    /** The key of an evaluation session's store of customizations, the erasable one, as the owner's [CUSTOMIZATIONS_KEY] is. */
    fun evaluationStoreKey(session: String): String = "$EVALUATION_PREFIX$session.customizations"

    /** The session whose key [alias] is, or null for a key of no session. */
    fun evaluationSessionOf(alias: String): String? =
        alias.takeIf { it.startsWith(EVALUATION_PREFIX) }?.removePrefix(EVALUATION_PREFIX)?.substringBefore('.')

    /** The prefix of every evaluation session's key, by which a debug build finds the keys that it left. */
    const val EVALUATION_PREFIX = "kestrel.eval."

    private const val PROVIDER = "AndroidKeyStore"

    /**
     * Returns the key [alias] and makes it when it does not exist yet. With [strongBox], a new key is made in StrongBox, or
     * without it when Keystore reports that StrongBox is not available.
     */
    @Synchronized
    fun getOrCreate(alias: String, strongBox: Boolean = false): SecretKey {
        find(alias)?.let { return it }
        if (strongBox) {
            try {
                return generate(alias, strongBox = true)
            } catch (e: StrongBoxUnavailableException) {
                // The device announced StrongBox but cannot make this key there; it is made without StrongBox below.
            }
        }
        return generate(alias, strongBox = false)
    }

    /** The aliases of Kestrel's keys that start with [prefix]. */
    @Synchronized
    fun aliases(prefix: String): List<String> =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.aliases().toList().filter { it.startsWith(prefix) }

    /** Returns the key [alias], or null when it does not exist; never makes one. */
    @Synchronized
    fun find(alias: String): SecretKey? = KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as SecretKey?

    /**
     * Deletes the key [alias] when it exists, so that nothing that it encrypted can be read again (crypto-shredding, design
     * 9.7 of sub-project 7). The next [getOrCreate] makes a new key; [find] finds none.
     */
    @Synchronized
    fun delete(alias: String) {
        KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias)
    }

    private fun generate(alias: String, strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setIsStrongBoxBacked(strongBox)
                .build(),
        )
        return generator.generateKey()
    }
}
