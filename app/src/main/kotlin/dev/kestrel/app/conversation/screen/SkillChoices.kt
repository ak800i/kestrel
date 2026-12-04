package dev.kestrel.app.conversation.screen

import dev.kestrel.customization.skills.SkillChoice
import dev.kestrel.customization.store.CustomizationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * The skills of the conversation field's `/` list (spec 22.6.3 and 22.7.1; plan 8F): [load] reads the skills that the
 * owner may start, `skills.startable()` of the store that [store] gives, on [reading], off the main thread, and keeps them
 * in [skills], in the order that `startable()` gives them (by name); a newer read replaces one that has not ended, so
 * that none lands late. A read that fails is reported to [report] by its class and keeps the skills of the last read;
 * the next read, as when the list opens again, tries again.
 * Only the main thread calls [load].
 */
internal class SkillChoices(
    private val scope: CoroutineScope,
    private val store: () -> CustomizationStore,
    private val report: (String, Throwable) -> Unit,
    private val reading: CoroutineContext = Dispatchers.IO,
) {
    private val state = MutableStateFlow<List<SkillChoice>>(emptyList())
    private var newest: Job? = null

    val skills: StateFlow<List<SkillChoice>> = state.asStateFlow()

    fun load() {
        newest?.cancel()
        newest = scope.launch {
            state.value = try {
                withContext(reading) { store().skills.startable() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Reading the skills of the / list", e)
                return@launch
            }
        }
    }

    override fun toString(): String = "SkillChoices(skills=${state.value.size})"

    companion object {
        /**
         * The prefix of the skills' names that the field's [text] lists: its words after a `/` at its first character, when
         * they hold no whitespace (spec 22.6.3); null when the field lists none.
         */
        fun prefix(text: String): String? = text.takeIf { it.startsWith('/') }?.substring(1)?.takeIf { rest -> rest.none(Char::isWhitespace) }

        /** The [skills] that the field's [text] lists: those whose names start with its [prefix], in the order of [skills]. */
        fun matching(skills: List<SkillChoice>, text: String): List<SkillChoice> {
            val prefix = prefix(text) ?: return emptyList()
            return skills.filter { it.name.startsWith(prefix) }
        }
    }
}
