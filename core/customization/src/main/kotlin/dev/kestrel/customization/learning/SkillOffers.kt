package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.customization.skills.SkillOperations
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow

/**
 * A verified task that may be offered as a skill (plan 8H): the task kind's [signature], its [recording], and the
 * [conversation] of the offer's command. toString prints only kinds and counts.
 */
internal class SkillOfferDraft(val signature: String, val recording: Recording, val conversation: String?) {
    override fun toString(): String = "SkillOfferDraft($recording, conversation=${conversation != null})"
}

/**
 * The skill offers' rules in the ledger of waiting suggestions (spec 22.8.1 and section 11.9; plan 8H, "Changes to the
 * design" 15 and 22). A task kind's repeated verified run is an offer in the usage row `skill-offers`, fixed words with no
 * model text, unless an offer for its signature waits, a draft of it waits for review, the owner rejected it, or it became
 * a skill already ([made]). Accept wants the offer's draft ([SuggestionOutcome.DraftWanted]), which [DraftedSkills.stage]
 * takes the offer for; an offer has no Edit. A signature's identity is the fingerprint of `skill` and the signature
 * ([fingerprint]): the rejected set keeps it, the newest [MADE_KEPT] that became skills are [made], and a draft's group of
 * candidates is named by it, so that a pending draft is found by its signature and "Drop this draft" rejects it
 * ([DraftedSkillSteps]).
 */
internal object SkillOffers : SuggestionKindRules<SkillOfferDraft, RowCodec.SkillOffer> {
    /** How many signatures that became skills the row keeps, the oldest going first (plan 8H, review 2, m9). */
    const val MADE_KEPT = 200

    override fun stored(read: Decoded): List<RowCodec.SkillOffer> = row(read)?.offers.orEmpty()

    override fun store(write: StoreWrite, waiting: List<RowCodec.SkillOffer>) = keep(write, waiting, made(write.read))

    override fun ref(waiting: RowCodec.SkillOffer): SuggestionRef = SuggestionRef.SkillOffer(waiting.id)

    override fun propose(write: StoreWrite, drafts: List<SkillOfferDraft>, waiting: List<RowCodec.SkillOffer>, rejected: Set<String>): List<RowCodec.SkillOffer> {
        val made = made(write.read).toSet()
        val drafting = drafting(write.read)
        val offers = mutableListOf<RowCodec.SkillOffer>()
        for (draft in drafts) {
            val fingerprint = fingerprint(draft.signature)
            val known = (waiting + offers).any { it.signature == draft.signature }
            if (known || fingerprint in rejected || fingerprint in made || fingerprint in drafting) continue
            val recording = draft.recording
            if (covered(write.read, recording.request)) continue
            offers += RowCodec.SkillOffer(write.newId(), draft.signature, draft.conversation, recording.request, recording.steps, write.read.now)
        }
        return offers
    }

    override fun accept(write: StoreWrite, waiting: RowCodec.SkillOffer): SuggestionOutcome {
        // The owner may have saved a routine since the offer, without adding a signature to the ledger.
        if (covered(write.read, waiting.request)) return SuggestionOutcome.Gone
        return SuggestionOutcome.DraftWanted(waiting.id, Recording(waiting.request, waiting.steps, waiting.signature), waiting.conversation)
    }

    private fun covered(read: Decoded, request: String): Boolean =
        SkillOperations.routines(read).any { (_, routine) -> routine.phrasings.any { RoutineMatcher.overlaps(request, it) } }

    override fun edit(write: StoreWrite, waiting: RowCodec.SkillOffer): SuggestionEdit? = null

    override fun fingerprint(waiting: RowCodec.SkillOffer): String = fingerprint(waiting.signature)

    /** The identity of the task kind of [signature]: the fingerprint of `skill` and the signature (plan 8H, decision 22). */
    fun fingerprint(signature: String): String = WaitingSuggestions.fingerprint("$KIND\n$signature")

    /** The task kind of [fingerprint] became a skill: an approved file of its draft. */
    fun made(write: StoreWrite, fingerprint: String) {
        val made = made(write.read)
        keep(write, stored(write.read), (made - fingerprint + fingerprint).takeLast(MADE_KEPT))
    }

    // The fingerprints of the task kinds that became skills, oldest first.
    private fun made(read: Decoded): List<String> = row(read)?.made.orEmpty()

    // The task kinds whose draft waits for review: the groups of the pending candidates that a draft staged.
    private fun drafting(read: Decoded): Set<String> =
        read.candidates().filter { it.origin is Origin.Drafted && it.kind != CandidateKind.DELETION }.mapNotNull { it.importId }.toSet()

    private fun row(read: Decoded): RowCodec.SkillOffers? = read.tables.usage(UsageIds.SKILL_OFFERS)?.payload?.let(RowCodec::skillOffers)

    private fun keep(write: StoreWrite, offers: List<RowCodec.SkillOffer>, made: List<String>) {
        if (offers.isEmpty() && made.isEmpty()) {
            write.tables.deleteUsage(UsageIds.SKILL_OFFERS)
        } else {
            write.tables.putUsage(UsageRow(UsageIds.SKILL_OFFERS, RowCodec.skillOffersPayload(RowCodec.SkillOffers(offers, made))))
        }
    }

    override fun toString(): String = "SkillOffers"

    // The word that starts a signature's fingerprint (plan 8H, decision 22: `skill\n<signature>`).
    private const val KIND = "skill"
}
