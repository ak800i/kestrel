package dev.kestrel.datatools.files

import android.content.Context
import android.os.Environment
import android.webkit.MimeTypeMap
import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.InstalledApp
import java.io.File
import java.time.ZonedDateTime

/**
 * The file tools of one round on Android (D56): [FileTool] on the phone's main shared storage, or on its folder [folder],
 * which they then see as the whole of it, as an evaluation session does. [ownFolder] reads the folder
 * that the owner chose for Kestrel's customizations anew at each call, by its path below the storage, and [isAgentFree] is
 * the round's list. [address] is the address by which another app may read a file.
 */
class AndroidFiles(context: Context, private val access: FileAccess, folder: String, isAgentFree: (String?) -> Boolean, ownFolder: suspend () -> String?, address: (File) -> String) : FilePort {
    private val tool = FileTool({ FilePlaces(File(Environment.getExternalStorageDirectory(), folder), listOfNotNull(ownFolder()), isAgentFree) }, ZonedDateTime::now, FileOffer(address, MimeTypeMap.getSingleton()::getMimeTypeFromExtension), AndroidApkReader(context.packageManager), access::installer)

    override fun allowed(): Boolean = access.allFiles()

    override suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult = tool.list(folder, name, type, sort, page)

    override suspend fun find(number: String): FileLookup = tool.find(number)

    override suspend fun read(item: FileItem): DataResult = tool.read(item)

    override suspend fun target(item: FileItem, folder: String?, name: String?): FileLookup = tool.target(item, folder, name)

    override suspend fun move(item: FileItem, target: FileItem): DataResult = tool.move(item, target)

    override suspend fun undeletable(item: FileItem): String? = tool.undeletable(item)

    override suspend fun delete(item: FileItem): DataResult = tool.delete(item)

    override suspend fun open(item: FileItem): DataResult = tool.open(item)

    override suspend fun apk(item: FileItem): ApkLookup = tool.apk(item)

    override suspend fun installed(packageName: String): InstalledApp? = tool.installed(packageName)

    override fun forget() = tool.forget()

    override fun toString(): String = "AndroidFiles($tool)"
}
