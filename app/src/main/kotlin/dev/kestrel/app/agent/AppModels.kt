package dev.kestrel.app.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.AppsPort
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.app.providers.ProviderGraph
import dev.kestrel.providers.client.PlanLimits
import dev.kestrel.providers.client.ProfileClient
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProvidersSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZonedDateTime

/**
 * A task's models (design D1, D5, D7 and D28 of sub-project 5; spec 22.2.6): the conversation's pinned model when it can
 * still be used ([PinnedModels]), else the default profile's two models, and the run's choice says which ([RunChoice]).
 * It waits up to 5 s for the store to answer, because just after the process starts the repository answers null although
 * a profile exists, and then gives null only when no default profile is set up. A task's [port] with a lightweight model
 * ID of its own (the debug hook's extra `model`) gets a client that resolves that ID for the lightweight role and the
 * profile's model for the versatile one. [choices] gives the conversation screen's picker its models.
 */
internal class AppModels(
    private val providers: () -> ProviderGraph,
    private val applied: StateFlow<ProvidersSetting?>,
    private val discovered: suspend (profileId: String) -> List<DiscoveredModel>,
    private val cache: CacheState,
    private val report: (String, Throwable) -> Unit,
) {
    suspend fun port(lightweight: String?, choice: ModelChoice): ModelPort? {
        val graph = stored()
        // A pin's client sends every request to the pinned model and prices it as that model (ProfileClient's roles).
        val pinned = pinnedProfile(graph, choice)?.let { profile ->
            val roles = PinnedModels.roles(profile.lightweight.id)
            graph.repository.client(profile.id)?.withRoles(roles)?.let { PinnedClient(profile, it, roles) }
        }
        val client = pinned?.client ?: graph.repository.defaultClient() ?: return null
        val profile = pinned?.profile ?: client.profile
        val info = ModelInfos.of(profile, graph.catalog.provider(profile.providerId), discovered(profile.id), lightweight)
            .copy(choice = runChoice(choice, pinned != null))
        val chosen = if (lightweight == null) client else withLightweight(graph, profile, lightweight, pinned?.roles ?: { it })
        return AppModelPort(info, cache, chosen::complete)
    }

    /**
     * How [choice] resolves now; a debug build's scripted model takes it, so that its run keeps the choice's rules. Auto
     * needs no provider, so it never waits for the providers' store.
     */
    suspend fun runChoice(choice: ModelChoice): RunChoice {
        if (choice !is ModelChoice.Pinned) return RunChoice.AUTO
        return runChoice(choice, pinnedProfile(stored(), choice) != null)
    }

    /** The models that the conversation screen's picker offers now (spec 22.2.6; plan 8B). */
    suspend fun choices(): List<PickerProfile> {
        val graph = stored()
        val setting = graph.stored.value
        val lists = setting?.profiles.orEmpty().associate { it.id to discovered(it.id) }
        return PinnedModels.choices(setting, graph.catalog) { lists[it].orEmpty() }
    }

    // The provider graph once its store has answered, or after STORED_WAIT_MILLIS.
    private suspend fun stored(): ProviderGraph {
        val graph = providers()
        withTimeoutOrNull(STORED_WAIT_MILLIS) { graph.stored.first { it != null } }
        return graph
    }

    private suspend fun pinnedProfile(graph: ProviderGraph, choice: ModelChoice): Profile? {
        val pin = choice as? ModelChoice.Pinned ?: return null
        return PinnedModels.pinned(pin, graph.stored.value, graph.catalog, discovered(pin.profileId))
    }

    private fun runChoice(choice: ModelChoice, pinned: Boolean): RunChoice = when {
        choice !is ModelChoice.Pinned -> RunChoice.AUTO
        pinned -> RunChoice.PINNED
        else -> RunChoice.FELL_BACK
    }

    // A pin's profile with both roles holding its model, the client that applies those roles, and the roles' rewrite.
    private class PinnedClient(val profile: Profile, val client: ProfileClient, val roles: (Profile) -> Profile)

    // The debug hook's lightweight model over the round's [roles] (a pin's, or none), by the client's one rewrite of the
    // profile, so that its target and its price follow the same model.
    private fun withLightweight(graph: ProviderGraph, profile: Profile, lightweight: String, roles: (Profile) -> Profile) = ProfileClient(
        profile,
        graph.catalog,
        applied,
        graph.resolver::resolve,
        graph::adapter,
        graph.localNetwork,
        graph::addSpending,
        NO_LIMITS,
        report = report,
        roles = { current -> roles(current).let { it.copy(lightweight = it.lightweight.copy(id = lightweight)) } },
    )

    override fun toString(): String = "AppModels"

    private companion object {
        const val STORED_WAIT_MILLIS = 5_000L

        // A comparison run of the debug hook does not mark a ChatGPT plan's limit.
        val NO_LIMITS = object : PlanLimits {
            override fun reached(profileId: String) = Unit

            override fun cleared(profileId: String) = Unit
        }
    }
}

/** The launcher apps of the owner's profile (design D11 of sub-project 5), read with the `<queries>` of spec 13.6. */
internal class AndroidApps(private val context: Context) : AppsPort {
    override suspend fun launcherApps(): List<LauncherApp> = withContext(Dispatchers.IO) {
        val packages = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        packages.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))
            .map { info ->
                val app = info.activityInfo.packageName
                LauncherApp(info.loadLabel(packages).toString(), app, version(packages, app))
            }
            .distinctBy { it.packageName }
    }

    override suspend fun label(packageName: String): String? = withContext(Dispatchers.IO) {
        val packages = context.packageManager
        try {
            packages.getApplicationLabel(packages.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun version(packages: PackageManager, app: String): String? = try {
        packages.getPackageInfo(app, PackageManager.PackageInfoFlags.of(0)).versionName
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }
}

/** Kestrel's working time, which a sleeping phone does not stop, and the local time of the task message. */
internal object AndroidAgentClock : AgentClock {
    override fun elapsedMillis(): Long = SystemClock.elapsedRealtime()

    override fun now(): ZonedDateTime = ZonedDateTime.now()
}
