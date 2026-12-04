package dev.kestrel.agent.port

/**
 * The names of the contacts that recent tasks found (D32 item 44 of sub-project 5; plan 8F, "Changes to the design" 11):
 * no customization but history, which the recogniser's boost words read and "Delete history" deletes (spec 13.5). Each
 * context binds it to its own settings.
 */
interface RecentContacts {
    /** Adds the names of contacts that `find_contact` found. */
    suspend fun add(names: List<String>)
}

/** The found contacts of a round that runs no task, such as "save that as": it keeps none. */
object NoRecentContacts : RecentContacts {
    override suspend fun add(names: List<String>) = Unit
}
