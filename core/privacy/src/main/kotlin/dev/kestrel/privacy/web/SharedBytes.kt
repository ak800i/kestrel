package dev.kestrel.privacy.web

import android.os.SharedMemory
import android.system.OsConstants

/** A read-only copy of [bytes] for the other process, or null for none, because shared memory cannot be empty. */
internal fun sharedBytes(bytes: ByteArray): SharedMemory? {
    if (bytes.isEmpty()) return null
    val memory = SharedMemory.create(null, bytes.size)
    val buffer = memory.mapReadWrite()
    try {
        buffer.put(bytes)
    } finally {
        SharedMemory.unmap(buffer)
    }
    memory.setProtect(OsConstants.PROT_READ)
    return memory
}

/** Copies the bytes out and closes the memory. Only `:reader` uses it: the main process maps no memory of `:reader`'s. */
internal fun SharedMemory?.takeBytes(): ByteArray {
    if (this == null) return ByteArray(0)
    return use {
        val buffer = mapReadOnly()
        try {
            ByteArray(buffer.remaining()).also(buffer::get)
        } finally {
            SharedMemory.unmap(buffer)
        }
    }
}
