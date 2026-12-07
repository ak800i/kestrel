package dev.kestrel.privacy.conversations

import dev.kestrel.privacy.crypto.ErasableKey
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * What Keystore holds for one alias, which every process's key object of it shares: the key, made when there is none,
 * and deleted by an erasure; [erased] counts the erasures of a key that existed, so that a first change that finds no
 * key to erase does not count. The next [failingErasures] erasures throw, as Keystore may, and keep the key.
 */
internal class MemoryKeystore {
    var key: SecretKey? = null
    var failingErasures = 0
    var erased = 0
    var made = 0
}

/** An [ErasableKey] in memory: this process's key object of [keystore]'s entry. */
internal class MemoryKey(private val keystore: MemoryKeystore = MemoryKeystore()) : ErasableKey() {
    var failingErasures: Int
        get() = synchronized(keystore) { keystore.failingErasures }
        set(value) = synchronized(keystore) { keystore.failingErasures = value }

    val erased: Int get() = synchronized(keystore) { keystore.erased }

    val made: Int get() = synchronized(keystore) { keystore.made }

    /** How many times this key object was used with the key as it is, as each decryption uses it. */
    var decryptions = 0
        private set

    val exists: Boolean get() = synchronized(keystore) { keystore.key != null }

    /** The key object of the same Keystore entry in the next process, which knows nothing of this one's checks. */
    fun inTheNextProcess() = MemoryKey(keystore)

    override fun get(): SecretKey = synchronized(keystore) {
        keystore.key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
            keystore.key = it
            keystore.made++
        }
    }

    override fun <T> withExisting(block: (SecretKey?) -> T): T = synchronized(keystore) {
        decryptions++
        block(keystore.key)
    }

    override fun erase() = synchronized(keystore) {
        if (keystore.failingErasures > 0) {
            keystore.failingErasures--
            throw KeyStoreException("the key could not be deleted")
        }
        if (keystore.key != null) keystore.erased++
        keystore.key = null
    }
}
