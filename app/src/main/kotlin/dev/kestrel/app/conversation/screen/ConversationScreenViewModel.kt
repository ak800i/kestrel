package dev.kestrel.app.conversation.screen

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.conversation.AndroidConversationClock
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.customization.SkillDrafting
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.providers.GoneModel
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.customization.skills.SkillChoice
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * One "Reply…" on question [question]'s card that the screen is to act on (design 10.3): each tap is a request of its
 * own, also for the same question, so that each one puts the keyboard on the field.
 */
internal class ReplyRequest(val question: Int) {
    override fun toString(): String = "ReplyRequest(question=$question)"
}

/**
 * The conversation screen's state across configuration changes (design 10.1 and 10.2 of sub-project 7; plan 7F): it keeps
 * [model], Task 6's one reducer, and feeds it every input through [ScreenFeed]: the conversation's view, the goal service's
 * foreground state, each input that the text channel gave (also one that the debug hook typed as if on the screen), the
 * microphone and the end of the listening that it started, "New conversation" and whether the screen is in front. The
 * owner's typed words and buttons go only through the text channel (design 12.2). [leaves] asks the activity to leave the
 * front; the model's own inputs, such as "Stop and start new"'s, go to the conversation from here for as long as the
 * model lives, so that a configuration change loses none and none waits for a screen that comes back. [visits] counts
 * the screen's arrivals in front, on each of which the card's buttons arm again.
 */
internal class ConversationScreenViewModel(private val graph: AppGraph, saved: SavedStateHandle) : ViewModel() {
    val model = ConversationScreenModel(AndroidConversationClock::wallMillis)

    private val feed = ScreenFeed(
        model,
        graph.conversations.view,
        graph.goalForeground.foreground,
        graph.textChannel.sent,
        graph.listening.commandWaitEnds,
        ::input,
    )

    /** The field's words; the quiet time is held while it holds some and the screen is in front (design 6.2). */
    val field = ScreenField(saved, graph.textChannel::composing)

    val view: StateFlow<ConversationView> get() = graph.conversations.view

    val card: StateFlow<OwnerCard?> get() = graph.cardDesk.open

    /** Each time the screen should leave the front, because the owner's goal works (design 10.2). */
    val leaves: Flow<Unit> get() = feed.leaves

    /** How many times the screen has come to the front: the card's buttons arm again on each visit (review of Task 7). */
    val visits: StateFlow<Int> get() = feed.visits

    val zone: ZoneId get() = AndroidConversationClock.zone()

    private val pages = MutableStateFlow<PastPagesState?>(null)

    /** The past conversations' pages while they are open (design 9.5), kept across configuration changes. */
    val pastPages: StateFlow<PastPagesState?> = pages.asStateFlow()

    val pastConversations: PastConversations get() = graph.pastConversations

    private val replying = MutableStateFlow<ReplyRequest?>(null)

    /**
     * The newest "Reply…" that the screen has not acted on yet (design 10.3): from the overlay's card, which opened the
     * screen for its question, or from the card on the past conversations' pages. It waits across a rotation but not
     * across the process, whose question numbers start again, and the screen clears it ([replied]) once it has put the
     * keyboard on the field, or when its question is no longer open.
     */
    val replyRequest: StateFlow<ReplyRequest?> = replying.asStateFlow()

    /** "Reply…" on question [question]'s card, outside the conversation's own field: a new request, also for the same question. */
    fun reply(question: Int) {
        replying.value = ReplyRequest(question)
    }

    /** The screen acted on [request]; a newer request stays. */
    fun replied(request: ReplyRequest) {
        replying.compareAndSet(request, null)
    }

    private val shownTranscript = MutableStateFlow<OpenTranscript?>(null)

    /**
     * The transcript of the conversation that the screen shows (plan 8B), kept across configuration changes with its pages
     * and its cache; a new conversation's closes the one before.
     */
    val transcript: StateFlow<OpenTranscript?> = shownTranscript.asStateFlow()

    private val pastShown = MutableStateFlow<PastPage?>(null)

    /**
     * The past conversation whose page is open, with its transcript, kept across configuration changes as the open
     * conversation's is (plan 8B): read when its page opens, and closed when the page goes, with its id or with the model.
     */
    val pastPage: StateFlow<PastPage?> = pastShown.asStateFlow()

    private val picker = PickerReads(viewModelScope, { graph.appModels.choices() }, graph::report)

    /**
     * The models that the picker offers (spec 22.2.6): read when the screen's model starts, whenever the conversation's
     * choice becomes a pinned model, whose name the top bar shows, and each time the picker opens; a read that failed says
     * so in the picker.
     */
    val pickerChoices: StateFlow<PickerChoices> get() = picker.choices

    private val skillReads = SkillChoices(viewModelScope, graph.startableStore::current, graph::report)

    /** The skills that the field's `/` list offers (spec 22.6.3; plan 8F), read again each time the list opens ([loadSkills]). */
    val skillChoices: StateFlow<List<SkillChoice>> get() = skillReads.skills

    fun loadSkills() = skillReads.load()

    /** The Skills tab's "Run"'s `/name ` for the field, once, when the screen comes to the front (spec 22.3.7; plan 8F). */
    fun takeOffer(): String? = graph.composerHandoff.take()

    /**
     * The owner's suggestions that the transcript's Suggestions cards show and answer (spec 22.8.1; plans 8E and 8H); an
     * accepted route tells the owner's folder, as the Customizations screen's approved changes do, and a skill offer's
     * "Draft it" drafts its skill here, which then waits on the Review tab.
     */
    val suggestions = SuggestionReads(viewModelScope, graph.suggestions, graph.skillDrafting, graph.skillDrafts.states, graph.ownerFolder::changed, graph::report)

    private val safety = graph.settings.observe(SettingKeys.SAFETY).map<SafetySettings, SafetySettings?> { it }
        .catch { error ->
            graph.report("Reading the safety mode for the conversation screen", error)
            emit(null)
        }
        .onStart { emit(null) }

    /** Whether Kestrel listens, what Speak does now, and the safety mode, for the status line and the Speak button. */
    val talk: StateFlow<TalkStatus> = combine(graph.listening.state, graph.listening.sessionPhase, safety, graph.listeningNames, TalkStatus::of)
        .stateIn(viewModelScope, SharingStarted.Eagerly, TalkStatus())

    /** The default profile's models that their provider no longer has (spec 10.6), which the screen offers to replace. */
    val goneModels: StateFlow<List<GoneModel>> = graph.providers.goneModels.ofDefault.flowOn(Dispatchers.IO)
        .catch { error -> graph.report("Reading the models that are gone", error) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun useInstead(gone: GoneModel) {
        viewModelScope.launch(graph.errors) { graph.providers.useInstead(gone) }
    }

    /** The menu's switch: starts, pauses or resumes listening, as the Quick Settings tile does (spec 8.6). */
    fun toggleListening() = graph.listening.send(Event.Toggle)

    /** The wall clock of the conversation's times, which the transcript's seconds count on. */
    val nowWall: () -> Long = AndroidConversationClock::wallMillis

    init {
        feed.start(viewModelScope)
        viewModelScope.launch {
            model.state.map { it.shown }.distinctUntilChanged().collect { id ->
                shownTranscript.value?.close()
                shownTranscript.value = id?.let(::openTranscript)
            }
        }
        viewModelScope.launch {
            pages.map { it?.opened }.distinctUntilChanged().collectLatest(::showPast)
        }
        loadPicker()
        viewModelScope.launch {
            graph.conversations.view.map { it.model }.distinctUntilChanged().collect { if (it is ModelChoice.Pinned) loadPicker() }
        }
    }

    // Conversation [id]'s transcript in a scope of its own, which its caller closes.
    private fun openTranscript(id: ConversationId): OpenTranscript = OpenTranscript(id, graph.conversationTranscript, viewModelScope, graph::report)

    // The past conversation [id]'s page: its body, and then its transcript, which stays open until the page shows another
    // conversation or none, or the model ends.
    private suspend fun showPast(id: ConversationId?) {
        pastShown.value = id?.let { PastPage.Loading }
        id ?: return
        val read = graph.pastConversations.transcript(id)
        if (read == null) {
            pastShown.value = PastPage.Gone
            return
        }
        val open = openTranscript(id)
        try {
            pastShown.value = PastPage.Shown(read, open)
            awaitCancellation()
        } finally {
            open.close()
        }
    }

    /** Reads the models that the picker offers now; a newer read replaces one that has not ended, so none lands late. */
    fun loadPicker() = picker.load()

    /** The picker's choice (spec 22.2.6): it counts from the conversation's next round. */
    fun chooseModel(choice: ModelChoice) = graph.conversations.chooseModel(choice)

    /** The screenshot that call [call] of run [run] sent, while the run lives (spec 22.2.1). */
    fun screenshot(run: String, call: String): Part.Image? = graph.conversations.screenshot(run, call)

    /** Gives the conversation the words of the field, which then is empty; a field without words changes nothing. */
    fun send() = field.send { text ->
        val input = graph.textChannel.read(text)
        if (input != null) graph.textChannel.submit(input)
        input != null
    }

    /** One of the screen's own inputs: Stop, Continue, Cancel or New conversation. */
    fun input(intent: InputIntent) = graph.textChannel.submit(graph.textChannel.input(intent))

    /** A button on the screen's copy of the open card, which reaches the conversation as an input (design 10.3). */
    fun choose(card: OwnerCard, choice: CardChoice) = graph.textChannel.choose(card.key, choice)

    /** Whether the screen is in front: the model, the card desk (the screen's copy or the overlay) and the quiet time follow it. */
    fun inFront(inFront: Boolean) {
        feed.inFront(inFront)
        graph.cardDesk.screenInFront(inFront)
        graph.outcomes.screenInFront(inFront)
        field.inFront(inFront)
    }

    /**
     * The microphone (design 10.1): as the side key does, Kestrel listens if it is off and waits for one command. The
     * screen's arm ends with the end of this tap's own listening (review M1 of Task 8).
     */
    fun listen() {
        val asked = card.value?.takeIf { it.answersAloud }
        if (asked != null) choose(asked, CardChoice.Speak) else model.listened(graph.listening::assist)
    }

    fun newConversation() = model.newConversation()

    fun openPast() {
        pages.value = PastPagesState()
    }

    /**
     * The tap on an outcome's notification (spec 14.6): conversation [id]'s page, unless the screen shows that conversation,
     * which it knows once the conversation has been restored, as after a tap that started Kestrel's process.
     */
    fun openOutcome(id: ConversationId) {
        viewModelScope.launch {
            graph.conversations.awaitRestored()
            pages.value = if (id == view.value.id) null else PastPagesRules.opened(PastPagesState(), id)
        }
    }

    fun closePast() {
        pages.value = null
    }

    /** Changes the open pages; a change to null closes them. */
    fun past(change: (PastPagesState) -> PastPagesState?) = pages.update { it?.let(change) }

    /**
     * The owner said yes to the deletion's question: the engine deletes the conversation, which never is the open one. Its
     * Delete waits from here until the engine's answer comes.
     */
    fun confirmDelete() {
        var id: ConversationId? = null
        past { state ->
            id = state.deleting
            PastPagesRules.confirmedDelete(state)
        }
        val confirmed = id ?: return
        viewModelScope.launch {
            val outcome = graph.pastConversations.delete(confirmed)
            past { PastPagesRules.deleted(it, confirmed, outcome) }
        }
    }

    /** "Continue this conversation" goes through the text channel, as the owner's other inputs do (design 9.6). */
    fun continuePast(id: ConversationId) {
        input(InputIntent.ContinueConversation(id))
        closePast()
    }

    override fun onCleared() {
        inFront(false)
        shownTranscript.value?.close()
    }

    override fun toString(): String = "ConversationScreenViewModel($model)"
}
