package dev.kestrel.app.customization

import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.RouteMemory
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
internal enum class RouteLearning { SUGGEST, AUTO }

@Serializable
internal data class LearnedRoute(
    val app: String,
    val signer: String,
    val path: String,
    val version: String?,
    val language: String?,
    val uses: Int = 1,
    val strikes: Int = 0,
) {
    override fun toString() = "LearnedRoute(uses=$uses, strikes=$strikes)"
}

internal class LearnedRoutes(private val settings: SettingsStore) : RouteMemory {
    private val lock = Mutex()

    suspend fun mode() = settings.get(MODE)
    suspend fun setMode(mode: RouteLearning) = settings.set(MODE, mode)
    suspend fun all(): List<LearnedRoute> = settings.get(ROUTES)
    suspend fun forget(route: LearnedRoute) = change { removeAll { it.app == route.app && it.signer == route.signer && it.path == route.path } }

    override suspend fun paths(app: String, signer: String): List<String> =
        all().filter { it.app == app && it.signer == signer }.asReversed().map { it.path }

    override suspend fun learn(signer: String, routes: List<RouteDraft>) = change {
        for (route in routes) {
            val key = RoutePath.key(route.path) ?: continue
            val app = route.packageName
            val old = firstOrNull { it.app == app && it.signer == signer && RoutePath.key(it.path) == key }
            if (old != null) remove(old)
            add(LearnedRoute(app, signer, route.path, route.version, route.language, (old?.uses ?: 0) + 1))
            val sameApp = filter { it.app == app }
            if (sameApp.size > MAX_ROUTES) remove(sameApp.first())
        }
    }

    override suspend fun miss(app: String, signer: String, paths: List<String>) = change {
        val rows = listIterator()
        while (rows.hasNext()) {
            val route = rows.next()
            if (route.app != app || route.signer != signer || route.path !in paths) continue
            if (route.strikes + 1 >= MAX_STRIKES) rows.remove() else rows.set(route.copy(strikes = route.strikes + 1))
        }
    }

    private suspend fun change(edit: MutableList<LearnedRoute>.() -> Unit) = lock.withLock {
        val current = when (val read = settings.read(ROUTES)) {
            StoredSetting.Absent -> emptyList()
            is StoredSetting.Value -> read.value
            is StoredSetting.Unreadable -> error("Cannot update unreadable routes")
        }
        settings.set(ROUTES, current.toMutableList().apply(edit))
    }

    private companion object {
        const val MAX_ROUTES = 20
        const val MAX_STRIKES = 2
        val MODE = SettingKey("route-learning", RouteLearning.serializer(), RouteLearning.SUGGEST)
        val ROUTES = SettingKey("learned-routes", ListSerializer(LearnedRoute.serializer()), emptyList())
    }
}
