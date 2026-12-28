package dev.kestrel.app.settings

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.app.R
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkDetailsTest {
    @Test
    fun onlyFullWithAProfileThatCanSearchNamesTheSearch() {
        assertEquals(listOf(R.string.network_full_detail, R.string.network_full_search), networkDetails(NetworkAccess.FULL, webSearch = true))
        assertEquals(listOf(R.string.network_full_detail), networkDetails(NetworkAccess.FULL, webSearch = false))
        assertEquals(listOf(R.string.network_restricted_detail), networkDetails(NetworkAccess.RESTRICTED, webSearch = true))
    }
}
