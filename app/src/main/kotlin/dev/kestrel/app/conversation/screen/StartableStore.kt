package dev.kestrel.app.conversation.screen

import dev.kestrel.customization.store.CustomizationStore

/**
 * The store whose skills the conversation field's `/` list offers (spec 22.6.3; plan 8F): the owner's ([owner]), whose
 * typed commands start them. A release build ([debuggable] false) always gives the owner's, as RoundModels ignores its
 * modelOverride there.
 */
internal class StartableStore(private val debuggable: Boolean, private val owner: () -> CustomizationStore) {
    /** Debug builds only: the store of a device test, which stands in for the owner's so that the test never writes his. */
    @Volatile
    internal var testStore: CustomizationStore? = null

    fun current(): CustomizationStore = testStore?.takeIf { debuggable } ?: owner()

    override fun toString(): String = "StartableStore(debuggable=$debuggable, test=${testStore != null})"
}
