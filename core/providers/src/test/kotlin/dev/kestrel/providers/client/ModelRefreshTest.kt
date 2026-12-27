package dev.kestrel.providers.client

import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.signin.SignInFixtures.catalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What "Refresh models" changes in the rows that a profile offers (spec 10.6; plan 2026-12-26). */
class ModelRefreshTest {
    private val copilot = Profile(
        "p1", "Copilot", "github-copilot", "github-copilot", AuthMethod.DEVICE_CODE, "c1",
        lightweight = ProfileModel("gpt-6-luna"), versatile = ProfileModel("claude-opus-5.5"),
    )

    private fun list(vararg ids: String, at: Long = 1L) = ModelList(ids.map { DiscoveredModel(it, it, tools = true) }, at)

    @Test
    fun aModelThatTheNewListAddsIsOfferedWithTheCatalogsPriceAndCountedAsNew() {
        val refresh = ModelRefresh.of(catalog, copilot, list("gpt-6-luna", "claude-opus-5.5"), list("gpt-6-luna", "claude-opus-5.5", "claude-sonnet-5.5", at = 2L))

        assertEquals(listOf("claude-sonnet-5.5"), refresh.added.map { it.id })
        assertTrue(refresh.added.single().prices.isNotEmpty())
        assertEquals(listOf("gpt-6-luna", "claude-opus-5.5", "claude-sonnet-5.5"), refresh.offer.rows.map { it.id })
        assertEquals(2L, refresh.offer.refreshedAt)
        assertEquals(emptyList<ModelRole>(), refresh.notOffered)
    }

    @Test
    fun aChosenModelThatTheNewListLacksIsNamedByItsRoleAndNothingElseIsCountedAsNew() {
        val refresh = ModelRefresh.of(catalog, copilot, list("gpt-6-luna", "claude-opus-5.5"), list("gpt-6-luna"))

        assertEquals(listOf(ModelRole.VERSATILE), refresh.notOffered)
        assertEquals(emptyList<String>(), refresh.added.map { it.id })
        assertEquals(listOf("gpt-6-luna"), refresh.offer.rows.map { it.id })
    }

    @Test
    fun aModelThatTheProvidersListNamesTwiceIsOfferedOnce() {
        val refresh = ModelRefresh.of(catalog, copilot, list(), list("gpt-6-luna", "claude-opus-5.5", "gpt-6-luna"))

        assertEquals(listOf("gpt-6-luna", "claude-opus-5.5"), refresh.offer.rows.map { it.id })
        assertEquals(listOf("gpt-6-luna", "claude-opus-5.5"), refresh.added.map { it.id })
    }

    @Test
    fun itsTextHoldsCountsAndNoModelName() {
        val text = ModelRefresh.of(catalog, copilot, list(), list("gpt-6-luna")).toString()

        assertEquals(false, text.contains("gpt-6-luna"))
    }
}
