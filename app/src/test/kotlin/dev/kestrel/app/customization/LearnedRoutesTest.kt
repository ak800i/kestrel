package dev.kestrel.app.customization

import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.app.agent.MemorySettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedRoutesTest {
    private fun route(label: String) = RouteDraft("example.notes", "Notes", "tap \"$label\"", "2", "en")

    @Test
    fun theOwnerOptsInAndCanForgetARouteWhileSessionsStaySeparate() = runTest {
        val owner = MemorySettings.store()
        val session = MemorySettings.store()
        val routes = LearnedRoutes(owner)
        assertEquals(RouteLearning.SUGGEST, routes.mode())
        routes.setMode(RouteLearning.AUTO)
        routes.learn("signer", listOf(route("Archive"), route("Archive")))
        val reopened = LearnedRoutes(owner)
        assertEquals(RouteLearning.AUTO, reopened.mode())
        assertEquals(2, reopened.all().single().uses)
        assertTrue(reopened.paths("example.notes", "replacement").isEmpty())
        assertEquals(listOf("tap \"Archive\""), reopened.paths("example.notes", "signer"))
        assertTrue(LearnedRoutes(session).all().isEmpty())
        reopened.forget(reopened.all().single())
        assertTrue(routes.all().isEmpty())
    }

    @Test
    fun twoMissesRemoveThePathAndTheTwentyFirstRouteEvictsTheOldestUnused() = runTest {
        val routes = LearnedRoutes(MemorySettings.store())
        val names = ('A'..'U').map { route("Menu $it") }
        routes.learn("signer", names.take(20))
        routes.learn("signer", listOf(names.first(), names.last()))
        assertEquals(20, routes.all().size)
        assertTrue(routes.all().none { it.path == names[1].path })
        repeat(2) { index ->
            routes.miss("example.notes", "signer", listOf(names.first().path))
            assertEquals(index == 0, routes.all().any { it.path == names.first().path })
        }
    }
}
