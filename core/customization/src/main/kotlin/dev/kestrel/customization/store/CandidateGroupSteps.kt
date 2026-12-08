package dev.kestrel.customization.store

import java.util.ServiceLoader

/**
 * The steps of whoever stages a group of candidates (spec 22.3.4; plan 8H's whole-plan review), which the store runs in
 * the transaction of the owner's approval of one of the group's candidates, right after its commit, and of his drop of
 * the group, right after its candidates went. Each acts only on the groups that it staged, by their [Candidate.origin],
 * so that the store holds no policy of theirs: the learning loop's drafted skills are one. The store finds them as the
 * installed services of this interface ([installed]), so that it depends on no package that stages groups.
 */
internal interface CandidateGroupSteps {
    /** [candidate], one of group [Candidate.importId], was approved in [write]'s transaction and committed. */
    fun approved(write: StoreWrite, candidate: Candidate)

    /** The pending candidates [dropped] of group [group] went in [write]'s transaction. */
    fun dropped(write: StoreWrite, group: String, dropped: List<Candidate>)

    companion object {
        /**
         * Every installed [CandidateGroupSteps], each named in this module's `META-INF/services`, found once for the
         * process.
         */
        val installed: List<CandidateGroupSteps> by lazy {
            ServiceLoader.load(CandidateGroupSteps::class.java, CandidateGroupSteps::class.java.classLoader).toList()
        }
    }
}
