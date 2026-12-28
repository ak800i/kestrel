package dev.kestrel.datatools.files

import dev.kestrel.agent.port.FilePort

/** The file tools of one round on Android (D56). */
class AndroidFiles(private val access: FileAccess) : FilePort {
    override fun allowed(): Boolean = access.allFiles()

    override fun toString(): String = "AndroidFiles"
}
