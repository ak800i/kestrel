package dev.kestrel.app.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** An APK of a release: where GitHub's API gives it, and what it must be ([sha256], [size]). */
@Serializable
data class ReleaseFile(val name: String, val url: String, val size: Long, val sha256: String)

/** A release of Kestrel: its [notes] in Markdown, and the [file] for this phone, null when it has none. */
@Serializable
data class Release(val version: String, val notes: String, val file: ReleaseFile?)

/** The names of a release's APKs, by which the update finds this phone's (docs/release-checklist.md, step 15). */
internal object ReleaseFiles {
    /** The APK with the native libraries of [abi] alone, or for null the universal one. */
    fun name(version: String, abi: String?): String = if (abi == null) "kestrel-$version.apk" else "kestrel-$version-$abi.apk"

    /**
     * The file for a phone with [abis], its best first: the APK of its first ABI, or else the universal one. An ABI that a
     * release adds or drops changes only which files it has. [ApkCheck] looks later whether the APK runs on the phone.
     */
    fun choose(version: String, files: List<ReleaseFile>, abis: List<String>): ReleaseFile? =
        listOfNotNull(abis.firstOrNull()?.let { name(version, it) }, name(version, null)).firstNotNullOfOrNull { name -> files.firstOrNull { it.name == name } }
}

/** GitHub's answer about a release, as far as Kestrel reads it. */
@Serializable
private data class GitHubRelease(@SerialName("tag_name") val tag: String, val body: String? = null, val assets: List<GitHubAsset> = emptyList())

@Serializable
private data class GitHubAsset(val name: String, val url: String, val size: Long, val digest: String? = null) {
    // A file without a hash cannot be checked, so it counts as missing.
    fun file(): ReleaseFile? = digest?.let(SHA256::matchEntire)?.let { ReleaseFile(name, url, size, it.groupValues[1]) }

    private companion object {
        val SHA256 = Regex("sha256:([0-9a-f]{64})")
    }
}

private val json = Json { ignoreUnknownKeys = true }

/** GitHub's release [text] for a phone with [abis], or null when it names no version. */
internal fun readRelease(text: String, abis: List<String>): Release? {
    val release = try {
        json.decodeFromString(GitHubRelease.serializer(), text)
    } catch (e: SerializationException) {
        return null
    }
    val version = release.tag.removePrefix("v")
    if (AppVersion.of(version) == null) return null
    // The workflow puts a paragraph before the notes that says which APK to pick, which Kestrel does itself.
    val paragraphs = release.body.orEmpty().replace("\r\n", "\n").split("\n\n")
    val notes = if (ReleaseFiles.name(version, null) in paragraphs.first()) paragraphs.drop(1) else paragraphs
    return Release(version, notes.joinToString("\n\n").trim(), ReleaseFiles.choose(version, release.assets.mapNotNull { it.file() }, abis))
}
