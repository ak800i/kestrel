package dev.kestrel.app.conversation.screen

import dev.kestrel.app.agent.PickerProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the model picker offers (spec 22.2.6; plan 8B): the [profiles] with their models from its last read that worked,
 * and whether its newest read [failed], which the picker's menu says. toString prints only counts.
 */
internal data class PickerChoices(val profiles: List<PickerProfile> = emptyList(), val failed: Boolean = false) {
    override fun toString(): String = "PickerChoices(profiles=${profiles.size}, failed=$failed)"
}

/**
 * The model picker's reads (spec 22.2.6; plan 8B): [load] reads the models that the picker offers with [read], in
 * [scope], and a newer read replaces one that has not ended, so that none lands late. A read that fails is reported to
 * [report] by its class and keeps the models of the last read, marked [PickerChoices.failed]; it never ends the app. The
 * next read, as when the picker opens again, tries again. Only the main thread calls [load].
 */
internal class PickerReads(
    private val scope: CoroutineScope,
    private val read: suspend () -> List<PickerProfile>,
    private val report: (String, Throwable) -> Unit,
) {
    private val state = MutableStateFlow(PickerChoices())
    private var newest: Job? = null

    val choices: StateFlow<PickerChoices> = state.asStateFlow()

    fun load() {
        newest?.cancel()
        newest = scope.launch {
            val profiles = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Reading the picker's models", e)
                state.update { it.copy(failed = true) }
                return@launch
            }
            state.value = PickerChoices(profiles)
        }
    }

    override fun toString(): String = "PickerReads(${state.value})"
}
