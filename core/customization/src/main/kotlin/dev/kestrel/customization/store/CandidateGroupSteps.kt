package dev.kestrel.customization.store

/**
 * The steps of whoever stages a group of candidates from an origin that the store does not own (spec 22.3.4; plan 8H's
 * whole-plan review), which the store runs in the transaction of the owner's approval of one of the group's candidates,
 * right after its commit, and of his drop of the group, right after its candidates went. Each acts on the groups of the
 * origins that it [owns], so that the store holds no policy of theirs: the learning loop's drafted skills are one. The store
 * takes them in its constructor, and refuses loudly to approve or drop a group whose origin needs steps
 * ([Origin.needsGroupSteps]) that none of them owns. Only this module implements it (its constructor is internal).
 */
abstract class CandidateGroupSteps internal constructor() {
    /** Whether these steps belong to the groups of [origin]. */
    internal abstract fun owns(origin: Origin): Boolean

    /** [candidate], one of group [Candidate.importId], was approved in [write]'s transaction and committed. */
    internal abstract fun approved(write: StoreWrite, candidate: Candidate)

    /** The pending candidates [dropped] of group [group] went in [write]'s transaction. */
    internal abstract fun dropped(write: StoreWrite, group: String, dropped: List<Candidate>)
}
