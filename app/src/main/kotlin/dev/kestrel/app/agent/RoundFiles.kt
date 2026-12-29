package dev.kestrel.app.agent

import android.content.Context
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.port.NoFiles
import dev.kestrel.datatools.files.AndroidFiles
import dev.kestrel.datatools.files.FileAccess
import java.io.File

/**
 * What the file tools (D56) need from Kestrel's parts: Android's [access], and the path of the folder that the owner chose
 * for his customizations ([ownFolder]), which they stay out of, and the [address] by which another app may read one file.
 */
internal class RoundFiles(private val context: Context, private val access: FileAccess, private val address: (File) -> String, private val ownFolder: suspend () -> String?) {
    fun allowed(): Boolean = access.allFiles()

    /** The file tools of a round with [settings], which see [folder] as the whole shared storage; none without a folder. */
    fun round(settings: AgentSettings, folder: String?): FilePort =
        if (folder == null) NoFiles else AndroidFiles(context, access, folder, settings.agentFree::isAgentFree, ownFolder, address)

    override fun toString(): String = "RoundFiles"
}
