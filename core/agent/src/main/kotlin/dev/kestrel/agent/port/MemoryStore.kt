package dev.kestrel.agent.port

import dev.kestrel.agent.memory.Routine

/**
 * What remains of Kestrel's memory in its encrypted settings until plan 8F (design D20 and D23 of sub-project 5; spec
 * 22.10): the contacts that tasks found (`FOUND_CONTACTS`), the screenshot approvals (`SCREENSHOT_APPROVALS`), the
 * routines (`ROUTINES`) and the counts of `finish` signatures (`ROUTINE_SIGNATURES`). The facts, aliases and route notes
 * are the store's since plan 8E (`GuidancePort.memory`, `MemoryWrites`, `Learning`).
 */
interface MemoryStore {
    /** Adds the names of contacts that `find_contact` found, for the boost words (D32 item 44). */
    suspend fun addFoundContacts(names: List<String>)

    suspend fun screenshotApproved(packageName: String, providerId: String): Boolean

    suspend fun approveScreenshots(packageName: String, providerId: String)

    suspend fun routines(): List<Routine>

    /** Stores [routine], replacing a routine with the same name. */
    suspend fun saveRoutine(routine: Routine)

    /** Counts one more `FINISHED` run of a task with [signature] and returns the new count. */
    suspend fun countSignature(signature: String): Int
}
