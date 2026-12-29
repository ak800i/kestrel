package dev.kestrel.app.listen

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.update.UpdateSetting
import dev.kestrel.app.update.UpdateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/** What the ends of Kestrel's processes mean on Android 13, which records an update as it records the owner's stop (D57). */
@RunWith(RobolectricTestRunner::class)
class AndroidExitRecordsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val kestrel = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).apply {
        longVersionCode = 170
        lastUpdateTime = AT
    }
    private val store = object : UpdateStore {
        override val setting = MutableStateFlow(UpdateSetting(installing = kestrel.longVersionCode))

        override suspend fun change(change: (UpdateSetting) -> UpdateSetting) = setting.updateAndGet(change)
    }

    private fun ends(reason: Int, at: Long) = shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
        ApplicationExitInfoBuilder.newBuilder().setProcessName(context.packageName).setReason(reason).setTimestamp(at).build(),
    )

    // Each start of Kestrel's process reads once.
    private fun nextStart() = runBlocking { AndroidExitRecords(context, store, sdk = 33).newest()?.reason }

    @Test
    fun hisStopWithinAMinuteAfterKestrelsOwnUpdateIsNotTheUpdate() {
        ends(ApplicationExitInfo.REASON_USER_REQUESTED, AT - 1_000)
        assertEquals(ExitReason.UPDATED, nextStart())

        ends(ApplicationExitInfo.REASON_USER_REQUESTED, AT + 30_000)
        assertEquals(ExitReason.UNCLEAR_STOP, nextStart())
    }

    @Test
    fun theUpdateIsOverAlsoWhenAnotherEndCameBeforeIt() {
        ends(ApplicationExitInfo.REASON_LOW_MEMORY, AT - 5_000)
        assertEquals(ExitReason.OTHER, nextStart())

        ends(ApplicationExitInfo.REASON_USER_REQUESTED, AT + 30_000)
        assertEquals(ExitReason.UNCLEAR_STOP, nextStart())
    }

    private companion object {
        const val AT = 1_798_550_000_000L
    }
}
