package dev.kestrel.customization.folder

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How the last bounded read of a file went (plan 8D, review I2), by its fixed word: read whole, too large for its limit,
 * or failed. A scan never reads a file again ahead of a file that it never tried.
 */
@Serializable
enum class ReadOutcome {
    @SerialName("read") READ,

    @SerialName("too-large") TOO_LARGE,

    @SerialName("failed") FAILED,
}

/**
 * What the last scan saw of one file (spec 22.4.3), by its path below the folder: its document [id], its [size] and
 * [modified] time as the provider reported them (each null when it did not), the [fingerprint] of the bytes that Kestrel
 * last read (null when it read none: a file too large, unreadable, or not yet read), how its last bounded read went
 * ([outcome], null when Kestrel never tried it) and the number of the scan that tried it ([attempt]). toString prints only
 * kinds: whether Kestrel read its bytes, and the outcome.
 */
@Serializable
data class SeenFile(
    val id: String,
    val size: Long? = null,
    val modified: Long? = null,
    val fingerprint: String? = null,
    val outcome: ReadOutcome? = null,
    val attempt: Long = 0,
) {
    override fun toString(): String = "SeenFile(read=${fingerprint != null}, outcome=$outcome)"
}

/** A file that the last scan listed as "Not used" (spec 22.4.4), with its reason. */
@Serializable
data class NotUsedFile(val path: String, val kind: NotUsedKind) {
    override fun toString(): String = "NotUsedFile($kind)"
}

/**
 * The scan's cursor (spec 22.4.3 and 22.9.1's "scan cursor"), an operational setting of the context: which folder record
 * it belongs to ([folder]), what the last scan saw of each file ([files]), the last known file that the content pass's
 * rotation read again ([rotation]), the files that it lists as not used, how many new files it [left] for the next scan,
 * and the number of the last scan ([scans]), which orders the discovery's retries. The sync stores it only after the
 * store took the scan's result, so a scan whose result was not applied leaves the cursor as it was.
 */
@Serializable
data class ScanCursor(
    val folder: String? = null,
    val files: Map<String, SeenFile> = emptyMap(),
    val rotation: String? = null,
    val notUsed: List<NotUsedFile> = emptyList(),
    val left: Int = 0,
    val scans: Long = 0,
) {
    /** This cursor when it belongs to [folder], else an empty one for it: what was seen in another folder counts as none. */
    fun of(folder: String): ScanCursor = if (this.folder == folder) this else ScanCursor(folder)

    override fun toString(): String = "ScanCursor(files=${files.size}, notUsed=${notUsed.size}, left=$left)"
}
