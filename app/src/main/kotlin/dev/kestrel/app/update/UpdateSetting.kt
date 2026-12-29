package dev.kestrel.app.update

import dev.kestrel.app.SettingKeys
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** How a check for updates ended. */
@Serializable
enum class CheckOutcome { DONE, LIMITED, OFFLINE, FAILED }

@Serializable
data class LastCheck(val at: Long, val outcome: CheckOutcome)

/**
 * What Kestrel stores of its updates (D57), encrypted like every setting: the switch [automatic]; the newest [release] that
 * GitHub named, with its [etag]; the [last] check that the owner sees, when one last worked ([checkedAt]), and until when
 * GitHub answers no more ([limitedUntil]); the version that the owner [skipped] and the one that a notification named
 * ([noticed]); the version that ran last ([ran]), by which a new one tells of itself once; and the version code of the APK
 * that Kestrel gave to Android's installer ([installing]), by which its first start after its own update knows it.
 */
@Serializable
internal data class UpdateSetting(
    val automatic: Boolean = true,
    val release: Release? = null,
    val etag: String? = null,
    val last: LastCheck? = null,
    val checkedAt: Long? = null,
    val limitedUntil: Long? = null,
    val skipped: String? = null,
    val noticed: String? = null,
    val ran: String? = null,
    val installing: Long? = null,
)

internal interface UpdateStore {
    val setting: Flow<UpdateSetting>

    /** Stores what [change] makes of the stored setting, and gives it. */
    suspend fun change(change: (UpdateSetting) -> UpdateSetting): UpdateSetting
}

internal class StoredUpdates(private val settings: SettingsStore) : UpdateStore {
    private val writes = Mutex()

    override val setting: Flow<UpdateSetting> = settings.observe(SettingKeys.UPDATES)

    override suspend fun change(change: (UpdateSetting) -> UpdateSetting): UpdateSetting = writes.withLock {
        val stored = settings.get(SettingKeys.UPDATES)
        change(stored).also { if (it != stored) settings.set(SettingKeys.UPDATES, it) }
    }
}
