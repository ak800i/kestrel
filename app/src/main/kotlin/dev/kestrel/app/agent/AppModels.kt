package dev.kestrel.app.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.AppsPort
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.ProviderSearch
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.app.clockForm
import dev.kestrel.app.providers.ProviderGraph
import dev.kestrel.app.providers.ProviderTexts
import dev.kestrel.providers.client.PlanLimits
import dev.kestrel.providers.client.ProfileClient
import dev.kestrel.providers.cost.PriceTable
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProvidersSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneOffset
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
        val selected = select(choice, pinnedProfile(graph, choice), graph.repository::client, graph.repository::defaultClient) ?: return null
        val profile = selected.profile
        val listed = discovered(profile.id)
        goneSentence = null
        val info = ModelInfos.of(profile, graph.catalog.provider(profile.providerId), listed, lightweight).copy(choice = selected.choice)
        val chosen = if (lightweight == null) selected.client else withLightweight(graph, profile, lightweight, selected.roles)
        // The debug hook's own model says nothing about the profile's.
        val watch = if (lightweight == null) watch(graph, selected, listed) else ModelWatch.None
        return AppModelPort(info, cache, { searchOf(chosen) }, watch, chosen::complete)
    }

    /** What Kestrel says of the newest round's model when its provider does not have it any more (spec 10.6), else null. */
    @Volatile
    var goneSentence: String? = null
        private set

    // A mark that cannot be stored is reported, and the task ends with the provider's own error or goes on.
    private fun watch(graph: ProviderGraph, selected: Selection, listed: List<DiscoveredModel>) = object : ModelWatch {
        private val marked = listed.filter { it.refused }.map { it.id }.toMutableSet()

        override suspend fun refused(role: ModelRole) = reported {
            val gone = graph.goneModels.refused(selected.profile, role) ?: return@reported
            goneSentence = if (selected.choice == RunChoice.PINNED) ProviderTexts.goneFromConversation(gone) else ProviderTexts.gone(gone)
        }

        override suspend fun answered(modelId: String) = reported {
            if (marked.remove(modelId)) graph.goneModels.answered(selected.profile.id, modelId)
        }

        private suspend fun reported(block: suspend () -> Unit) = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Keeping whether a provider still has a model", e)
        }
    }

    /** Whether a round of the default profile can search the web now (D55). */
    suspend fun hasWebSearch(): Boolean = stored().repository.defaultClient()?.let { searchOf(it) } != null

    /**
     * How [choice] resolves now, by the rule of [port] ([resolve]); a debug build's installed model takes it, so that its
     * run keeps the choice's rules. Auto needs no provider, so it never waits for the providers' store.
     */
    suspend fun runChoice(choice: ModelChoice): RunChoice {
        if (choice !is ModelChoice.Pinned) return RunChoice.AUTO
        val graph = stored()
        return resolve(choice, pinnedProfile(graph, choice), graph.repository::client).choice
    }

    /** The models that the conversation screen's picker offers now (spec 22.2.6; plan 8B). */
    suspend fun choices(): List<PickerProfile> {
        val graph = stored()
        val setting = graph.stored.value
        val lists = setting?.profiles.orEmpty().associate { it.id to discovered(it.id) }
        val prices = PriceTable(graph.catalog)
        val today = LocalDate.now(ZoneOffset.UTC)
        return PinnedModels.choices(setting, graph.catalog, { profile, model -> prices.priceFor(profile, model.id, model.name, today) }) { lists[it].orEmpty() }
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

    /**
     * A round's client: the [profile] whose models the agent is told of, the [client] that sends its requests, how the
     * conversation's choice resolved ([choice]), and the [roles] that the client applies to the stored profile (a pin's, or
     * none).
     */
    class Selection(val profile: Profile, val client: ProfileClient, val choice: RunChoice, val roles: (Profile) -> Profile) {
        override fun toString(): String = "Selection(profileId=${profile.id}, choice=$choice)"
    }

    /** How a choice resolved ([resolve]): the run's [choice], and the pin's selection when the pin is used. */
    class Resolution(val choice: RunChoice, val pinned: Selection?) {
        override fun toString(): String = "Resolution(choice=$choice, pinned=${pinned != null})"
    }

    // The debug hook's lightweight model over the round's [roles] (a pin's, or none), by the client's one rewrite of the
    // profile, so that its target and its price follow the same model, with the owner's switches only of a role that is
    // that model (PinnedModels.profileModel).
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
        roles = { current -> roles(current).let { it.copy(lightweight = PinnedModels.profileModel(it, lightweight)) } },
        webSearch = graph.webSearch,
    )

    override fun toString(): String = "AppModels"

    companion object {
        private const val STORED_WAIT_MILLIS = 5_000L

        /**
         * The one rule of how [choice] resolves (spec 22.2.6), which the round's client ([select]) and the run's choice of an
         * installed model ([runChoice]) both follow: the pin is used when [pinned] (the pin's profile with both roles its
         * model) is given and its profile has a client ([client] by its id), and then [Resolution.pinned] is that client's
         * selection, which applies the pin's roles to every request, so that each goes to the pinned model and is priced
         * as it; otherwise a pin falls back and Auto stays Auto.
         */
        fun resolve(choice: ModelChoice, pinned: Profile?, client: (String) -> ProfileClient?): Resolution {
            val selection = pinned?.let { profile ->
                val roles = PinnedModels.roles(profile.lightweight.id)
                client(profile.id)?.let { Selection(profile, it.withRoles(roles), RunChoice.PINNED, roles) }
            }
            val resolved = when {
                selection != null -> RunChoice.PINNED
                choice is ModelChoice.Pinned -> RunChoice.FELL_BACK
                else -> RunChoice.AUTO
            }
            return Resolution(resolved, selection)
        }

        /**
         * The round's client for [choice] by [resolve]: the pin's selection, or the default profile's client
         * ([defaultClient]) with the resolved choice. Null when the pin is not used and no default profile is set up.
         */
        fun select(choice: ModelChoice, pinned: Profile?, client: (String) -> ProfileClient?, defaultClient: () -> ProfileClient?): Selection? {
            val resolution = resolve(choice, pinned, client)
            resolution.pinned?.let { return it }
            val fallback = defaultClient() ?: return null
            return Selection(fallback.profile, fallback, resolution.choice) { it }
        }

        /** The web search of [client]'s profile (D55), or null when it has none, or none that its sign-in may use now. */
        suspend fun searchOf(client: ProfileClient): ProviderSearch? {
            val has = try {
                client.hasWebSearch()
            } catch (e: ProviderException) {
                false
            }
            return if (has) ProviderSearch { query, taskId -> client.search(query, RequestMeta(taskId, agentStep = true)) } else null
        }

        // A comparison run of the debug hook does not mark a ChatGPT plan's limit.
        private val NO_LIMITS = object : PlanLimits {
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
                val installed = packageInfo(packages, app)
                val signer = installed?.signingInfo?.apkContentsSigners?.singleOrNull()?.let {
                    java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString()
                }
                LauncherApp(info.loadLabel(packages).toString(), app, installed?.versionName, signer)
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

    private fun packageInfo(packages: PackageManager, app: String) = try {
        packages.getPackageInfo(app, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }
}

/** Kestrel's working time, which a sleeping phone does not stop, and the local time of the task message in the phone's form. */
internal class AndroidAgentClock(private val context: Context) : AgentClock {
    override fun elapsedMillis(): Long = SystemClock.elapsedRealtime()

    override fun now(): ZonedDateTime = ZonedDateTime.now()

    override val form: ClockForm get() = context.clockForm
}
