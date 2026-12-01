# Kestrel sub-project 8, plan 8G: Agent-First Routing and the "Ask Kestrel?" Offer, Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An unnamed "open" or "launch" phrase that is clearly a task for the phone, such as the owner's "Open Gmail and find emails from Turkish Airlines", gets the "Ask Kestrel?" offer of design spec section 22.7.2 and decision D53: the feedback bar and a card show the phrase for 8 s, and only the card's **Ask** or a named "Kestrel, yes" or "Kestrel, ask" (only the button while another app's audio plays) gives it to the conversation as a spoken command. Nothing leaves the phone and no words are kept before the acceptance; an unnamed "yes" never accepts; every exclusion of section 22.7.2 is checked when the phrase is routed, when the offer shows and when the owner accepts it, and a change that makes one true ends the offer at once.

**Architecture:** `InstantRouting` (`:core:commands`) returns a `Route`: an instant command (bare speech included) or a `TaskPhrase` of one of two kinds. The Orchestrator's rules run a `TaskPhrase` as the bare speech that it is today; when that run acted on nothing, the rules show the offer, a new activity `Work.OFFERING` whose state (`Offer`), exclusions, answers, ends and 10 s pause live in a new `OfferRules` beside `Rules`. The rules read what has the focus through one value per event, `InputFocus`, which the instant commands' text part reads from the newest snapshot with the one check `privateInput`, widened to the three sensitive categories (`SensitiveInput` in `:core:safety`). The card goes through `CardDesk` as every card does (`CardOffers`, `OwnerCard.offer`), with a touch outside it ending the offer through the card window's own outside-touch report. The signals that can end a standing offer (a settled screen, the agent-free list, other apps' audio) reach the rules as events. An accepted phrase becomes `Effect.Converse(InputIntent.Command(phrase))`, exactly what "Kestrel, <phrase>" gives.

**Tech Stack:** Kotlin, Android (minSdk 33), JUnit 4 and kotlinx-coroutines-test on the JVM, the instrumented tests of `:app` through Kestrel's scripts, Pester 5 for the scripts' tests, PowerShell for the device steps.

## Global Constraints

- Package and application ID `dev.kestrel`; licence GPL-3.0-or-later. This plan adds no dependency, no permission, no network access and no database version; the privacy audit's rules do not change.
- The owner's hard rule (AGENTS.md): no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom at the nearest line is a fault of the plan: stop and ask the controller.
- **Nothing of an offer leaves the phone or is kept before its acceptance** (section 22.7.2): the phrase lives only in the Orchestrator's state; no `toString` of a new type prints a word of it; the activity log gets only the fixed texts of `OfferNote`; no request goes to a provider and no conversation, record or allowance starts. Never print, log or write into a result the owner's words, screen text or a transcript (section 13.5).
- Device steps run only in Task 11, on kestrel-api37, never with `--live`, and never on the AVD `zoran`, the S23+ or the A71. Each device command starts with the emulator's exact check, written without the word throw: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }`. If the check fails or no emulator runs, start it with `scripts\start-emulator.ps1` and use the serial that it prints.
- kestrel-api37 holds the owner's own Google account and Kestrel's Copilot profile: no step uninstalls Kestrel there, clears its data, signs an account in or out, or changes a profile. Task 11 compares the owner's data before and after each step (`Get-OwnerDataState`, `Compare-OwnerData` in `scripts\lib\DeviceGuard.ps1`). Only builds that contain plan 6D's Task 1 may be installed there (AGENTS.md, database version 4); every build of this plan does.
- Run Gradle only through `scripts\gradle.ps1`, one build at a time, and stop it with `scripts\gradle.ps1 --stop` at the end of each task that builds; when the controller's brief says that agents run in parallel, take `H:\Code\kestrel\.superpowers\sdd\gradle.lock` as the brief says. Install only through `scripts\install.ps1`; run device tests only through `scripts\command-test.ps1`, `scripts\voice-test.ps1`, `scripts\connected-test.ps1` and `scripts\eval.ps1`. Cold-boot kestrel-api37 with `scripts\cold-boot.ps1 -Serial <serial>` before each long device suite, and close it only with `scripts\stop-emulator.ps1`.
- After a change of a script or a script's test, run `scripts\test-scripts.ps1` (Task 8 changes `scripts\tests\Corpus.Tests.ps1`).
- The JVM tests run on CI's Ubuntu too: no JVM test needs Windows, a device or a network. The repository uses LF line endings. Commit only the files that a task names, with an explicit path; never push, amend or rebase.
- Every commit message ends with the line `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`.
- This plan is `docs/superpowers/plans/2026-11-30-sp8g-agent-first-routing.md`. A plan is frozen once committed; a later difference goes into `.superpowers/sdd/progress.md`.

## Before you start

- The code is branch `sp3` at `586ef583` (the fourth round of the "open" fix, after plan 8.0's spec at `376c845e`) or a later commit; the controller names the commit in each brief. 8G needs plan 8.0 only and does not depend on plans 8A to 8F (section 18.8: it touches `:core:commands`, the Orchestrator, `CardDesk` and the listening page); it may run beside them. If one of them has changed a text that a task below replaces, stop and ask the controller.
- **The base counts at `586ef583`**, as `@Test` annotations in the sources (`git grep -c -E "^\s*@Test\b" HEAD -- <folder>`): `:core:commands` 187, `:core:safety` 165, `:core:screen` 116, `:app` JVM 960 (`app/src/test` 839 and `app/src/testDebug` 121), `:app` device tests 524 (`dev.kestrel.app.commands` 112, which `scripts\command-test.ps1` runs, and `dev.kestrel.app.voice` 98, which `scripts\voice-test.ps1` runs), and the scripts' Pester cases as `scripts\test-scripts.ps1` reports them (the newest run in progress.md, run-r2-5b, reported 677). The fix's round 3 reported 186 run tests for `:core:commands` and 953 for `:app` JVM; the annotations count one `@Test(timeout = …)` and the tests that a run skips too. At the start of Task 1, measure the run counts: `scripts\gradle.ps1 :core:commands:test :core:safety:test :core:screen:testDebugUnitTest :app:testDebugUnitTest; foreach ($dir in 'core\commands\build\test-results\test', 'core\safety\build\test-results\test', 'core\screen\build\test-results\testDebugUnitTest', 'app\build\test-results\testDebugUnitTest') { $n = 0; Get-ChildItem $dir -Filter *.xml | ForEach-Object { $n += [int]([xml](Get-Content $_.FullName -Raw)).testsuite.tests }; "$dir $n" }; scripts\gradle.ps1 --stop; scripts\test-scripts.ps1`, and note them in Task 1's report as C₀, S₀, R₀, A₀ and P₀. Each task gives its counts as "N + k" from these. If a count differs from what a task expects, stop and ask the controller.
- Before each task, check that every text that the task replaces exists, and exists once, in its file as the earlier tasks left it, and run `git status --short`. The worktree may hold other agents' uncommitted files: commit only this plan's files, by path. If a text is missing, or a file that the task changes shows changes that are not the task's own, stop and ask the controller.
- Tasks 1 to 10 need no device. Task 11 runs on kestrel-api37 alone.

## Decisions, and the evidence for them

- **The route is a type of its own.** `InstantRouting.route` returns `Route?`: `Route.Instant(command)` for an instant command or bare speech (`Command.Bare`), and `TaskPhrase(command, kind)` for an "open" phrase that is clearly a task. Both carry the `Command` that the executor runs (`Route.command`), so the executor never sees a `TaskPhrase` and the frozen command model (`Command.kt`) does not change. `TaskPhrase` is not a `Command`: it is bare speech with a classification, which only the Orchestrator reads.
- **The two kinds, by the open command's own rule.** "An app and a task" is `OpenApps`' existing rule (X's leading words are exactly an app's name and more words follow, unless a longer app's name fits), exposed as `OpenApps.namesAnAppAndATask(command, installed)` over the same apps that `find` looks among. "No app" is `find` without `exact` returning `AppFind.None`, not "an app and a task", with at least three words in X once `OpenApps`' own ending rule dropped polite words and "app" (`OpenApps.nameWords`). The classification never reads `exact`: dictation is an exclusion, not a part of the kind. `AppFind.Unknown` (the work profile's apps unknown) is never a task phrase, because X may name an app.
- **The offer comes after the bare speech has run.** A `TaskPhrase` runs as bare speech exactly as today: dictation types it, a password field spells it, and otherwise it acts only as a strict bare label (sections 9.6 and 9.7). Only when that run ended `IGNORED` with nothing to say or show, so that the phrase acted as nothing, does the offer show. This is the exclusion "the phrase acted as a strict bare label", read from the executor's own result rather than guessed in the rules, and it gives the three checks of section 22.7.2 three distinct moments in the rules: when the phrase is routed (`startCommand`), right before the offer shows (`commandEnded`), and when the owner accepts it (`accept`).
- **One read of the focus per event, `InputFocus`.** The rules already read the text part's dictation rule through a function per event (`dictates`, plan of the "open" fix, round 4). The offer needs more of the same snapshot: whether a sensitive field has the focus, whether dictation is on (also in a phone number field, where `dictates` is false for words that are no number), whether a text field has the focus while the keyboard shows, and the app in front. So `EventReading` bundles the existing `dictates` with a new `focus: () -> InputFocus`, and every function of the rules that carried `dictates` carries `reading: EventReading`. `FocusReading.of` computes `InputFocus` as a pure function of a snapshot and the text part's `EditingState`, so that JVM tests check it, and `TextCommands.focus()` gives it from the newest snapshot without a binder call, as `privateInput` and `dictates` did.
- **`privateInput` names three categories.** `SensitiveInput` (`:core:safety`) classifies an element as a password field, a field of the credentials category of section 12.2 by its names (code, PIN, password, card number, CVV, CVC and their Serbian words), or an element that marks itself as data-sensitive. `ContextRules.isCredential` reads the first two from it, so the safety check and `privateInput` share one definition. `InputFocus.privateInput` is the kind, or null; the bar keeps "Typing in a password field." for a password and says "Typing in a private field." for the other two, and the offer is excluded for any of them.
- **The rules hold only what they already hold, plus the offer's own state.** Section 22.7.3: the exclusions are read from the state that the rules hold (mode, screen, call, microphone, goal, work, question, Kestrel's own request), the last offer's end (`offerPause`), the switch (`offerToAsk`), the agent-free list (`agentFree`, the settings' `AgentFreeApps` value itself, whose one rule `isAgentFree` the exclusion calls, Kestrel's own app included) and the focus. `AgentFreeApps` becomes a data class, so that two states with the same list are equal. Other apps' audio (`otherAudio`) only decides what accepts the offer. The new state values arrive as events (`Event.Options`, `Event.AgentFree`, `Event.OtherAudio`), as the follow-up window's length and the apps do.
- **A change ends the offer through one post-step check.** `OfferRules.endIfExcluded` runs after every step, as `endFollowUp` does for the follow-up window: when an offer stands and its activity is no longer `OFFERING` (the assistant gesture took it, Kestrel turned off) or an exclusion became true (a goal started, a question asks, the mode, the screen, a call, the microphone, the switch, or the focus at a `ScreenSettled`), it ends with `OfferNote.ENDED`. A settled screen reaches the rules as `Event.ScreenSettled`, which `AppGraph` sends only while an offer stands, from a new `ScreenSession.settled`, so that nothing changes for the screen layer otherwise.
- **The 10 s pause follows every end but an acceptance.** The exclusion names an offer that was "dismissed or timed out", and the ends name "another qualifying phrase gets its own offer after the 10 s pause"; so every end without acceptance starts the pause, also an end by another utterance or an exclusion. An acceptance starts none. Kestrel turning off clears the pause, because a TV's flicker is no longer at stake once Kestrel is off.
- **One deadline, 8 s after the offer showed.** Section 22.7.2 fixes the offer's time ("8 s from the moment that the offer shows, as a fixed constant") and 22.7.3 gives the rules "the phrase and its deadline". So `Offer.deadline` is the moment of its show plus `OfferRules.MILLIS`, on the clock that `EventReading.now` reads (the Orchestrator's monotonic `SystemClock.uptimeMillis`, through Listening; the JVM tests give their own), and every timer and every second on the bar comes from it:
  - the show arms `Effect.TimeOffer(deadline)`;
  - an utterance that starts while the offer stands (`Event.Speaking`) may finish: `TimeOffer(deadline, answering = true)` lets the Orchestrator wait until the later of the deadline and the start plus `answerMillis`;
  - every transcript that keeps the offer (an unnamed "yes", or a named one while another app's audio plays) and every `Event.NothingHeard` arm the timer to the deadline again, and end the offer at once as timed out when the deadline has passed; nothing else moves the deadline;
  - `Feedback.Offer` carries the milliseconds left to the deadline, which Listening's countdown starts from, so that the bar and the rules agree.
- **The answers, by the same rule as the conversation's.** `OfferAnswers` reads a transcript as section 22.7.2 lists the answers: after the name, "yes" or "ask" with polite words accepts; "no", "dismiss", "cancel" or "stop", with or without the name, dismisses; an unnamed "yes", "ask", "do it" or "go ahead" asks for the name and leaves the offer standing; anything else is another utterance, which ends the offer and is routed as it would be without it. While another app's audio plays, the named acceptance only says on the bar that the button is needed. "The name" is `Requests`' reading of section 8.3: a `Request.Task` carries the words after it. The words are compared after the one rule that drops the fillers and the name, `AnswerWords.phrase`, which `VoiceAnswers` reads too (section 22.7.3: "read by the same rule").
- **"Kestrel" on its own, and then "yes", does not accept.** An acceptance is one utterance that holds the name and the yes, so that the yes is tied to the offer that the owner sees at that moment. "Kestrel" alone is "any other utterance" of section 22.7.2: it ends the offer, which is then forgotten, and Kestrel answers "Yes?" as section 8.3 says; the "yes" after it is the command "yes" for the conversation, as it is without an offer. `OfferRulesTest#kestrelAloneEndsTheOfferAndTheYesAfterItIsACommandOfItsOwn` holds this, and `docs/instant-commands.md` tells the owner to say "Kestrel, yes" in one go.
- **Existing device tests that now raise an offer.** `AppCommandsTest#anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech` says "open Clock and set an alarm for seven" and then "open Clock and reply" without the name on the commands fixture: the first now gets an offer (Clock is installed: an app and a task), and the second, another utterance, ends it, while the 10 s pause keeps its own back. The test still passes as it is; Task 9 makes it check exactly that, so that the gate expects the note, the card and their end. `TextCommandsTest#anOpenSentenceThatNamesNoAppIsDictatedAndStartsNoGoal` and `#inAPhoneNumberFieldANearMissOfAnAppsNameOpensTheApp` dictate (no offer); `AppCommandsTest#anUnnamedOpenThatNamesNoAppIsBareSpeech` says two words (no task phrase); the named, typed and follow-up phrases of the other suites and the eval's tasks never reach the routing of unnamed speech.
- **A touch elsewhere, through the card itself.** The instant commands and the goals share the screen session's one touch watcher, which a command's question starts and stops. A second user of it, whose stop could come after a command's start, would race with them. So the offer's card watches for a touch outside itself: `CardQuestion.outsideTouch` adds `FLAG_WATCH_OUTSIDE_TOUCH` to the card's window, and an `ACTION_OUTSIDE` ends the card with `CardEnd.TouchedOutside`, which the card desk delivers as `CardChoice.Elsewhere` to a card that `endsOnTouchElsewhere`: the same path as its other answers (section 22.7.3).
- **Kestrel's own cards share one key counter.** A hand-over's card and an offer's card have no question number; `OwnCardKeys` gives both negative keys from one counter, so that they never meet each other or a question's number.
- **The bar.** `Feedback.Offer` carries the offer, the milliseconds left to its deadline and what the bar says (`OfferBar`); Listening counts the seconds down from them as it does for the follow-up window, under its own `BarOwner.Offer`, and stops and lets the bar go whenever `privateInput` is true at a tick (section 13.5). Kestrel does not speak the offer.
- **The corpus.** Group `offer` holds phrases that get the offer, with the scene `offer-apps` as the launcher's apps; group `offer-answer` holds "Kestrel, yes", "Kestrel, ask", "yes" and "no thanks". Their expected readings are `Requests`' as they are; `CorpusVerdict.offer` judges the first group by the route's kind and the second by `OfferAnswers`. The hook answers them as `offer=`, never as `command=`, and `scripts\voice-eval.ps1` prints them as a total of their own ("Offer lines read as intended"), so that "Commands that lead to the correct action", whose targets of section 8.3 (95 % Kokoro, 88 % Piper) were set over the instant-command lines, keeps its meaning.
- **Sections 8.3, 9.5 and 12.1 and the conversation screen's menu.** Plan 8.0 already wrote the offer into sections 8.3, 9.5, 12.1, 8.9, 15 and Appendix A, so Task 10 only checks them. Section 18.8 lists "the conversation screen's menu" in 8G's row; section 22.7.1 says that the menu gains "Customizations", whose screen arrives with plan 8C (section 22.3.7). 8G must not depend on 8C, so it adds no menu entry: the conversation screen stays the launcher, unchanged. So that the entry is not lost, Task 10 moves it in section 18.8 from 8G's row to 8C's, and section 22.7.1 names plan 8C for it.

## Not in this plan

- The offer's counts per week for the emulator's runs and the decision whether the trigger should widen: plan 8I reads the activity log's `OfferNote` entries (section 22.7.4).
- The voice evaluation's run with the new lines: Task 8 adds the lines and their verdicts, and plan R3 runs `scripts\voice-eval.ps1` for the release candidate (section 18.8, "the voice evaluation (8G touches the routing)").
- The conversation screen's menu entry "Customizations" (plan 8C).

## File structure

| File | Change |
|---|---|
| `core/commands/src/main/kotlin/dev/kestrel/commands/InstantRouting.kt` | `Route`, `TaskPhrase`, `route()` returns `Route?` (Task 1) |
| `core/commands/src/main/kotlin/dev/kestrel/commands/InstalledApps.kt` | `OpenApps.namesAnAppAndATask(command, installed)`, `nameWords`, the private `among` (Task 1) |
| `core/commands/src/test/kotlin/dev/kestrel/commands/InstantRoutingTest.kt`, `OpenAppsTest.kt` | +3, +1 (Task 1) |
| `core/commands/src/test/kotlin/dev/kestrel/commands/CorpusTest.kt` | +1 (Task 8) |
| `core/safety/src/main/kotlin/dev/kestrel/safety/SensitiveInput.kt` | new: `SensitiveKind`, `SensitiveInput` (Task 2) |
| `core/safety/src/main/kotlin/dev/kestrel/safety/ContextRules.kt` | `isCredential` reads `SensitiveInput` (Task 2) |
| `core/safety/src/main/kotlin/dev/kestrel/safety/AgentFreeApps.kt` | a data class, which the rules' state holds (Task 4) |
| `core/safety/src/test/kotlin/dev/kestrel/safety/SensitiveInputTest.kt` | new, 2 (Task 2) |
| `core/screen/src/main/kotlin/dev/kestrel/screen/overlay/CardQuestion.kt`, `QuestionCard.kt` | `outsideTouch`, `CardEnd.TouchedOutside` (Task 5) |
| `core/screen/src/main/kotlin/dev/kestrel/screen/ScreenSession.kt` | `settled` (Task 6) |
| `app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt` | new: `InputFocus`, `EventReading` (Task 3); `EventReading.now` (Task 4) |
| `app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferRules.kt` | new: `Offer`, `OfferNote`, `OfferBar`, `OfferExclusion`, `OfferRules` (Task 4) |
| `app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferAnswers.kt` | new (Task 4) |
| `app/src/main/kotlin/dev/kestrel/app/orchestrator/AnswerWords.kt` | new: the answers' shared words without fillers and the name (Task 4) |
| `app/src/main/kotlin/dev/kestrel/app/orchestrator/VoiceAnswers.kt` | reads `AnswerWords` (Task 4) |
| `app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt`, `Orchestrator.kt` | `reading`, the offer (Tasks 1, 3, 4) |
| `app/src/main/kotlin/dev/kestrel/app/commands/FocusReading.kt` | new (Task 3) |
| `app/src/main/kotlin/dev/kestrel/app/commands/CommandRunner.kt`, `InstantCommands.kt`, `TextCommands.kt` | `focus()` in place of `privateInput()` (Task 3) |
| `app/src/main/kotlin/dev/kestrel/app/listen/Listening.kt`, `ListeningOptions.kt`, `OwnedBar.kt` | the focus, the offer's effects and bar, the switch (Tasks 3, 4) |
| `app/src/main/kotlin/dev/kestrel/app/listen/OfferCards.kt` | new: the port (Task 4) |
| `app/src/main/kotlin/dev/kestrel/app/listen/OtherAudioWatch.kt` | new (Task 6) |
| `app/src/main/kotlin/dev/kestrel/app/conversation/OwnerCard.kt`, `OwnerSupport.kt`, `TextChannel.kt` | `Ask`, `Dismiss`, `Elsewhere`, `OwnerCard.offer`, the outside touch, the shared keys (Task 5) |
| `app/src/main/kotlin/dev/kestrel/app/conversation/OwnCardKeys.kt`, `CardOffers.kt` | new (Task 5) |
| `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt` | wiring (Tasks 5, 6) |
| `app/src/main/kotlin/dev/kestrel/app/settings/ListeningPage.kt`, `app/src/main/res/values/strings.xml`, `strings_card.xml` | the switch, the card's words (Tasks 5, 7) |
| `app/src/debug/kotlin/dev/kestrel/app/debug/CorpusVerdict.kt`, `EvalHooks.kt` | the two groups' verdict `offer`, the hook's `offer=` (Task 8) |
| `scripts/lib/Corpus.ps1`, `scripts/voice-eval.ps1` | the offer's lines counted and printed apart from the instant commands (Task 8) |
| `app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferRulesTest.kt`, `OfferAnswersTest.kt`, `app/src/test/kotlin/dev/kestrel/app/commands/FocusReadingTest.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/CardOffersTest.kt`, `app/src/test/kotlin/dev/kestrel/app/listen/OtherAudioUsagesTest.kt` | new |
| `app/src/test/kotlin/dev/kestrel/app/orchestrator/OpenRoutingTest.kt`, `OrchestratorTest.kt`, `app/src/test/kotlin/dev/kestrel/app/listen/ListeningTest.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/OwnerCardTest.kt`, `CardDeskTest.kt`, `app/src/testDebug/kotlin/dev/kestrel/app/debug/CorpusVerdictTest.kt` | changed |
| `app/src/androidTest/kotlin/dev/kestrel/app/commands/OfferCommandsTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/voice/OfferTest.kt` | new (Task 9) |
| `app/src/androidTest/kotlin/dev/kestrel/app/commands/TextCommandsTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/settings/SettingsAppTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/commands/AppCommandsTest.kt` | changed (Tasks 3, 7, 9) |
| `testapp/src/main/kotlin/dev/kestrel/testapp/SensitiveActivity.kt`, `testapp/src/main/AndroidManifest.xml`, `testapp/src/main/res/values/ids_text.xml` | the sensitive fixture (Task 9) |
| `corpus/commands.txt`, `corpus/scenes.txt`, `scripts/tests/Corpus.Tests.ps1` | the lines, and a Pester case of the offer's share (Task 8) |
| `docs/superpowers/specs/2026-11-12-kestrel-design.md`, `docs/instant-commands.md`, `docs/testing.md` | Task 10, with 18.8's rows of 8C and 8G and 22.7.1 |

---

### Task 1: `TaskPhrase` in `InstantRouting`

**Files:**
- Modify: `core/commands/src/main/kotlin/dev/kestrel/commands/InstantRouting.kt`, `core/commands/src/main/kotlin/dev/kestrel/commands/InstalledApps.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt`
- Test: `core/commands/src/test/kotlin/dev/kestrel/commands/InstantRoutingTest.kt`, `core/commands/src/test/kotlin/dev/kestrel/commands/OpenAppsTest.kt`

**Interfaces:**
- Produces: `sealed interface Route { val command: Command; data class Instant(override val command: Command) : Route }`; `data class TaskPhrase(override val command: Command.Bare, val kind: TaskPhrase.Kind) : Route` with `enum class Kind { APP_AND_TASK, NO_APP }` and `val text: String`; `InstantRouting.route(text, installed, dictating): Route?`; `OpenApps.namesAnAppAndATask(command, installed): Boolean`; `OpenApps.nameWords(command): Int`. Task 4 reads them.

Counts: `:core:commands` C₀ + 4 (InstantRoutingTest + 3, OpenAppsTest + 1).

- [ ] **Step 1: Write the failing tests**

In `InstantRoutingTest.kt`, replace:

```kotlin
    private fun route(text: String, installed: InstalledApps<InstalledApp>? = owners, dictating: Boolean = false) =
        InstantRouting.route(text, installed, dictating)
```

with:

```kotlin
    // The command that the executor runs for [text], as the tests before plan 8G checked it.
    private fun route(text: String, installed: InstalledApps<InstalledApp>? = owners, dictating: Boolean = false) =
        InstantRouting.route(text, installed, dictating)?.command

    private fun routed(text: String, installed: InstalledApps<InstalledApp>? = owners, dictating: Boolean = false) =
        InstantRouting.route(text, installed, dictating)

    private fun task(text: String, kind: TaskPhrase.Kind) = TaskPhrase(Command.Bare.of(text.trim()), kind)
```

and add these three tests before `theInstalledAppsNeverShowANameInTheirTextForm`:

```kotlin
    // Design spec, section 22.7.2: the first kind of a phrase that is clearly a task, an app and a task.
    @Test
    fun anOpenOfAnAppAndATaskIsATaskPhrase() {
        for (said in listOf(
            "Open Gmail and find emails from Turkish Airlines", "Launch Chrome and search.", "Please open Gmail and reply to Ana.",
            "Open Clock and set an alarm for seven",
        )) {
            assertEquals(said, task(said, TaskPhrase.Kind.APP_AND_TASK), routed(said))
        }
        assertEquals(
            task("Open work Gmail and reply to Ana.", TaskPhrase.Kind.APP_AND_TASK),
            routed("Open work Gmail and reply to Ana.", withWork),
        )
    }

    // The second kind: three words or more that name no app that the launcher shows.
    @Test
    fun anOpenOfThreeWordsOrMoreThatNamesNoAppIsATaskPhrase() {
        for (said in listOf("Open the email from Turkish Airlines", "Open the attachment and check it", "Launch the app that plays my podcasts.")) {
            assertEquals(said, task(said, TaskPhrase.Kind.NO_APP), routed(said))
        }
    }

    // A short miss stays the near miss that the matcher answers, or bare speech; an app's name, the punctuation of
    // dictation, a sentence without "open" at its start and an "open" before the apps are read are no task phrase.
    @Test
    fun shortMissesNamesAndEveryOtherPhraseAreNoTaskPhrase() {
        val longer = InstalledApps(listOf(App("Google"), App("Google Maps")), WorkProfile.ABSENT)

        assertEquals(Route.Instant(PhoneCommand.OpenApp("G mail", work = false)), routed("Open G mail"))
        assertEquals(Route.Instant(bare("Open Quorbex Zyntal.")), routed("Open Quorbex Zyntal."))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Camera now", work = false)), routed("open Camera now"))
        assertEquals(Route.Instant(PhoneCommand.OpenApp("Google Map", work = false)), routed("Open Google Map", longer))
        assertEquals(Route.Instant(checkNotNull(CommandParser.parse("open quote"))), routed("open quote"))
        val chatter = "I think we should open the email later."
        assertEquals(Route.Instant(checkNotNull(CommandParser.parse(chatter))), routed(chatter))
        assertTrue(routed(chatter)?.command is Command.Bare)
        assertTrue(routed("Open the email from Turkish Airlines", installed = null) is Route.Instant)
        assertFalse("Turkish" in task("Open the email from Turkish Airlines", TaskPhrase.Kind.NO_APP).toString())
    }
```

In `OpenAppsTest.kt`, add `import org.junit.Assert.assertFalse` and `import org.junit.Assert.assertTrue` after `import org.junit.Assert.assertEquals`, and add this test after `twoAppsWithTheNameAskWhichOneAndAnUnknownNameFindsNone`:

```kotlin
    // Design spec, sections 9.5 and 22.7.2: the routing reads "an app and a task", and the words of X without its
    // ending, by the rule by which find() reads them.
    @Test
    fun anAppAndATaskAndTheWordsOfTheNameFollowFindsRule() {
        val installed = InstalledApps(listOf(App("Gmail"), App("Google"), App("Google Maps")), WorkProfile.ABSENT)

        assertTrue(OpenApps.namesAnAppAndATask(open("Gmail and find emails"), installed))
        assertTrue(OpenApps.namesAnAppAndATask(open("Google and search"), installed))
        assertFalse(OpenApps.namesAnAppAndATask(open("Gmail"), installed))
        assertFalse(OpenApps.namesAnAppAndATask(open("Google Map"), installed))
        assertEquals(4, OpenApps.nameWords(open("the email from Ana please")))
        assertEquals(2, OpenApps.nameWords(open("the Clock app")))
    }
```

- [ ] **Step 2: Run them, and see them fail**

Run: `scripts\gradle.ps1 :core:commands:test --tests dev.kestrel.commands.InstantRoutingTest --tests dev.kestrel.commands.OpenAppsTest; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference 'TaskPhrase'`, `'Route'`, `'command'` and `'nameWords'`.

- [ ] **Step 3: Write the route**

Replace the whole of `InstantRouting.kt` with:

```kotlin
package dev.kestrel.commands

/**
 * What [InstantRouting] makes of an utterance without Kestrel's name (design spec, sections 9.5 and 22.7.2). [command]
 * is what the executor runs: the instant command, or [Command.Bare] for bare speech, a [TaskPhrase] included, which
 * dictation types and which otherwise acts only as a strict bare label.
 */
sealed interface Route {
    val command: Command

    /** An instant command, or bare speech that no rule reads. */
    data class Instant(override val command: Command) : Route
}

/**
 * Bare speech that is clearly a task for the phone (design spec, section 22.7.2): an unnamed "open" or "launch" phrase
 * that is no instant command, and that is an app and a task ([Kind.APP_AND_TASK], "Open Gmail and find emails from
 * Turkish Airlines") or names no app in three words or more ([Kind.NO_APP], "Open the email from Turkish Airlines"). It
 * runs as the bare speech [command] is; the Orchestrator may then offer to ask the agent. Its text form shows no words.
 */
data class TaskPhrase(override val command: Command.Bare, val kind: Kind) : Route {
    enum class Kind { APP_AND_TASK, NO_APP }

    /** The words as the recogniser wrote them, which the offer shows and the agent would get. */
    val text: String get() = command.text

    override fun toString() = "TaskPhrase($kind, ${command.text.length} characters)"
}

/**
 * Decides, before anything acts or speaks, what an utterance without Kestrel's name is for the instant commands (design
 * spec, section 9.5). Every phrase is read by [CommandParser]; an "open X" or "launch X" stays an instant command only
 * when X names an app among [InstalledApps] by the open command's own rule ([OpenApps]). Otherwise the phrase is no
 * command but bare speech, as any phrase that no rule reads: dictation types it, and otherwise it acts only as a strict
 * bare label (sections 9.6 and 9.7); such a phrase is a [TaskPhrase] when it is clearly a task (section 22.7.2). The
 * spoken punctuation of dictation ("open quote") and every other command stay as the parser reads them. While dictation
 * is on, only an app's exact name makes "open X" a command, so that dictated text is typed; otherwise a near miss of the
 * recogniser still names the app. With Kestrel's name, the words go to the conversation whole and never reach this.
 */
object InstantRouting {
    // Section 22.7.2: a phrase that names no app is a task from three words of X on, so that a short misheard name stays
    // the near miss that the matcher answers with "Which one?" or nothing.
    private const val NO_APP_WORDS = 3

    /**
     * The route of [text], or null when it has no words. [installed] is null while the apps are unknown, before their
     * first read or while Android does not give them; an "open X" then stays an instant command, which reads them itself.
     * [dictating]: dictation would type [text] into the focused field, as the executor's text part reads it.
     */
    fun route(text: String, installed: InstalledApps<InstalledApp>?, dictating: Boolean): Route? {
        val command = CommandParser.parse(text) ?: return null
        if (command !is PhoneCommand.OpenApp || installed == null) return Route.Instant(command)
        val bare = Command.Bare.of(text.trim())
        // While dictating, words that name no known app are typed, also while the work profile's apps are unknown.
        return when (val found = OpenApps.find(command, installed, exact = dictating)) {
            AppFind.None -> {
                // While dictating, find() read only exact names; the kind reads the open command's normal rule.
                val named = if (dictating) OpenApps.find(command, installed) else found
                taskKind(command, installed, named)?.let { TaskPhrase(bare, it) } ?: Route.Instant(bare)
            }
            AppFind.Unknown -> Route.Instant(if (dictating) bare else command)
            else -> Route.Instant(command)
        }
    }

    // The kind of a phrase that names no app by the open command's own rule, whose result is [found]; a near miss of an
    // app's name, which [found] names, is none.
    private fun taskKind(command: PhoneCommand.OpenApp, installed: InstalledApps<InstalledApp>, found: AppFind<InstalledApp>): TaskPhrase.Kind? = when {
        OpenApps.namesAnAppAndATask(command, installed) -> TaskPhrase.Kind.APP_AND_TASK
        found == AppFind.None && OpenApps.nameWords(command) >= NO_APP_WORDS -> TaskPhrase.Kind.NO_APP
        else -> null
    }
}
```

In `InstalledApps.kt`, replace:

```kotlin
    fun <A : InstalledApp> find(command: PhoneCommand.OpenApp, installed: InstalledApps<A>, exact: Boolean = false): AppFind<A> {
        val reachable = !command.work || installed.workProfile == WorkProfile.PRESENT
        val among = when {
            !command.work -> installed.apps
            reachable -> installed.apps.filter { it.work }
            else -> installed.apps.filter { !it.work }
        }
        val name = withoutEnding(command.name)
```

with:

```kotlin
    fun <A : InstalledApp> find(command: PhoneCommand.OpenApp, installed: InstalledApps<A>, exact: Boolean = false): AppFind<A> {
        val reachable = reachable(command, installed)
        val among = among(command, installed)
        val name = withoutEnding(command.name)
```

replace:

```kotlin
        if (namesAnAppAndATask(name, apps)) return AppFind.None
```

with:

```kotlin
        if (appAndTask(name, apps)) return AppFind.None
```

and replace:

```kotlin
    private fun withoutEnding(name: String): String {
```

with:

```kotlin
    /**
     * Whether X's leading words are exactly the name of an app among those that [find] looks in and more words follow, so
     * that X is an app and a task (design spec, sections 9.5 and 22.7.2), by the rule by which [find] finds none for it.
     */
    fun <A : InstalledApp> namesAnAppAndATask(command: PhoneCommand.OpenApp, installed: InstalledApps<A>): Boolean =
        appAndTask(withoutEnding(command.name), among(command, installed))

    /** How many words X has once polite words and "app" at its end are dropped, as [find] drops them (section 22.7.2). */
    fun nameWords(command: PhoneCommand.OpenApp): Int = Normalizer.words(withoutEnding(command.name)).size

    private fun reachable(command: PhoneCommand.OpenApp, installed: InstalledApps<*>): Boolean =
        !command.work || installed.workProfile == WorkProfile.PRESENT

    // "Open X" looks among all the apps; "open work X" among the work profile's, or, without one that Kestrel can use,
    // among the owner's, so that the command can say why it cannot open the work app.
    private fun <A : InstalledApp> among(command: PhoneCommand.OpenApp, installed: InstalledApps<A>): List<A> = when {
        !command.work -> installed.apps
        reachable(command, installed) -> installed.apps.filter { it.work }
        else -> installed.apps.filter { !it.work }
    }

    private fun withoutEnding(name: String): String {
```

and rename the private function `private fun namesAnAppAndATask(name: String, apps: List<InstalledApp>): Boolean {` to `private fun appAndTask(name: String, apps: List<InstalledApp>): Boolean {` (its one caller is the line above).

- [ ] **Step 4: Keep the Orchestrator's two calls on the command that runs**

In `app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt`, replace:

```kotlin
        val parsed = InstantRouting.route(text, state.apps, dictating) ?: return Step(state, listOf(shown))
```

with:

```kotlin
        val parsed = InstantRouting.route(text, state.apps, dictating)?.command ?: return Step(state, listOf(shown))
```

and replace:

```kotlin
        val parsed = InstantRouting.route(text, state.apps, dictatingNow)
```

with:

```kotlin
        val parsed = InstantRouting.route(text, state.apps, dictatingNow)?.command
```

Nothing else changes in this task: a `TaskPhrase` runs as the bare speech that it is, as before.

- [ ] **Step 5: Run the module's and the Orchestrator's tests**

Run: `scripts\gradle.ps1 :core:commands:test :app:testDebugUnitTest --tests 'dev.kestrel.app.orchestrator.*'; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`; `:core:commands` C₀ + 4 tests, all passing, among them the three new tests of `InstantRoutingTest` and the new one of `OpenAppsTest`; the Orchestrator's tests as before (`OpenRoutingTest` still sees `RunCommand(1, Command.Bare.of(text), text)` for every unnamed "open" that names no app).

- [ ] **Step 6: Commit**

```powershell
git add core/commands/src/main/kotlin/dev/kestrel/commands/InstantRouting.kt core/commands/src/main/kotlin/dev/kestrel/commands/InstalledApps.kt core/commands/src/test/kotlin/dev/kestrel/commands/InstantRoutingTest.kt core/commands/src/test/kotlin/dev/kestrel/commands/OpenAppsTest.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt
git commit -m "commands: the routing returns a route, and an unnamed 'open' that is an app and a task or names no app in three words is a TaskPhrase (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 2: `SensitiveInput`, the three categories of private input

**Files:**
- Create: `core/safety/src/main/kotlin/dev/kestrel/safety/SensitiveInput.kt`
- Modify: `core/safety/src/main/kotlin/dev/kestrel/safety/ContextRules.kt`
- Test: `core/safety/src/test/kotlin/dev/kestrel/safety/SensitiveInputTest.kt`

**Interfaces:**
- Produces: `enum class SensitiveKind { PASSWORD, CREDENTIAL, DATA_SENSITIVE }`; `object SensitiveInput { fun of(element: ScreenElement): SensitiveKind?; fun credentialField(element: ScreenElement): Boolean }`. Task 3 reads `of`.

Counts: `:core:safety` S₀ + 2.

- [ ] **Step 1: Write the failing test**

Create `core/safety/src/test/kotlin/dev/kestrel/safety/SensitiveInputTest.kt`:

```kotlin
package dev.kestrel.safety

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three categories of private input (design spec, sections 12.2, 13.5 and 22.7.2), which one check names. */
class SensitiveInputTest {
    private fun field(hint: String? = null, viewId: String? = null, password: Boolean = false, dataSensitive: Boolean = false, editable: Boolean = true) =
        ScreenElement(
            key = "field", windowId = 1, bounds = IntRect(0, 0, 100, 40), editable = editable, focused = true, hint = hint,
            viewId = viewId, password = password, dataSensitive = dataSensitive,
        )

    @Test
    fun aPasswordACredentialsFieldByItsNamesAndADataSensitiveElementAreEachTheirKind() {
        assertEquals(SensitiveKind.PASSWORD, SensitiveInput.of(field(hint = "Name", password = true)))
        for (named in listOf(field(hint = "Card number"), field(hint = "CVV"), field(hint = "PIN"), field(viewId = "com.bank:id/otp_code"), field(hint = "Lozinka"))) {
            assertEquals(SensitiveKind.CREDENTIAL, SensitiveInput.of(named))
        }
        assertEquals(SensitiveKind.DATA_SENSITIVE, SensitiveInput.of(field(hint = "Note", dataSensitive = true)))
        assertEquals(SensitiveKind.DATA_SENSITIVE, SensitiveInput.of(field(dataSensitive = true, editable = false)))
        assertNull(SensitiveInput.of(field(hint = "Message")))
        // A button that names a code is no field of the credentials category.
        assertNull(SensitiveInput.of(field(hint = "Send code", editable = false)))
    }

    @Test
    fun theSafetyChecksCredentialsFieldsAreTheSameFields() {
        assertTrue(SensitiveInput.credentialField(field(hint = "Card number")))
        assertTrue(SensitiveInput.credentialField(field(password = true)))
        assertFalse(SensitiveInput.credentialField(field(hint = "Note", dataSensitive = true)))
        assertFalse(SensitiveInput.credentialField(field(hint = "Message")))
    }
}
```

- [ ] **Step 2: Run it, and see it fail**

Run: `scripts\gradle.ps1 :core:safety:test --tests dev.kestrel.safety.SensitiveInputTest; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference 'SensitiveInput'` and `'SensitiveKind'`.

- [ ] **Step 3: Write `SensitiveInput`, and let `ContextRules` read it**

Create `core/safety/src/main/kotlin/dev/kestrel/safety/SensitiveInput.kt`:

```kotlin
package dev.kestrel.safety

import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenTree

/** The kinds of private input (design spec, sections 12.2, 13.5 and 22.7.2). */
enum class SensitiveKind { PASSWORD, CREDENTIAL, DATA_SENSITIVE }

/**
 * The one definition of private input (design spec, section 22.7.2): a password field; a field that section 12.2 puts in
 * the credentials category by its names (a code, PIN, password, card number, CVV or CVC field, in English and Serbian, as
 * whole words of its label, hint, description or view ID); and an element that marks itself as data-sensitive. The
 * safety check's credentials rule reads the first two ([credentialField]); `privateInput` in `:app` reads all three.
 */
object SensitiveInput {
    private val CREDENTIAL_WORDS = setOf("code", "otp", "pin", "kod", "sifra", "lozinka", "password", "card number", "cvv", "cvc")

    /** The kind of private input that [element] is, or null. */
    fun of(element: ScreenElement): SensitiveKind? = when {
        element.password -> SensitiveKind.PASSWORD
        element.editable && namedForCredentials(element) -> SensitiveKind.CREDENTIAL
        element.dataSensitive -> SensitiveKind.DATA_SENSITIVE
        else -> null
    }

    /** Whether [element] is a field of the credentials category: a password field, or a field named for one. */
    fun credentialField(element: ScreenElement): Boolean =
        element.password || (element.editable && namedForCredentials(element))

    private fun namedForCredentials(element: ScreenElement): Boolean =
        listOf(element.label, element.hint, element.contentDescription, ScreenTree.idName(element.viewId)?.replace('_', ' '))
            .any { LabelWords.holdsWord(it, CREDENTIAL_WORDS) }
}
```

In `ContextRules.kt`, delete the line:

```kotlin
    private val CREDENTIAL_WORDS = setOf("code", "otp", "pin", "kod", "sifra", "lozinka", "password", "card number", "cvv", "cvc")
```

and replace:

```kotlin
        val element = snapshot.elements[index]
        if (element.password) return true
        val names = listOf(element.label, element.hint, element.contentDescription, ScreenTree.idName(element.viewId)?.replace('_', ' '))
        if (element.editable && names.any { LabelWords.holdsWord(it, CREDENTIAL_WORDS) }) return true
        val inWindow = snapshot.elements.filter { it.windowId == element.windowId }
```

with:

```kotlin
        val element = snapshot.elements[index]
        // The fields of the category are the ones that privateInput names too (section 22.7.2).
        if (SensitiveInput.credentialField(element)) return true
        val inWindow = snapshot.elements.filter { it.windowId == element.windowId }
```

- [ ] **Step 4: Run the module's tests**

Run: `scripts\gradle.ps1 :core:safety:test; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`, S₀ + 2 tests, all passing; `ContextRulesTest`'s credentials cases as before.

- [ ] **Step 5: Commit**

```powershell
git add core/safety/src/main/kotlin/dev/kestrel/safety/SensitiveInput.kt core/safety/src/main/kotlin/dev/kestrel/safety/ContextRules.kt core/safety/src/test/kotlin/dev/kestrel/safety/SensitiveInputTest.kt
git commit -m "safety: one definition of private input, a password, a credentials field by its names or a data-sensitive element, which the credentials rule reads (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 3: One read of the focus per event, and `privateInput` widened

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt`, `app/src/main/kotlin/dev/kestrel/app/commands/FocusReading.kt`
- Modify: `app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/Orchestrator.kt`, `app/src/main/kotlin/dev/kestrel/app/commands/CommandRunner.kt`, `app/src/main/kotlin/dev/kestrel/app/commands/InstantCommands.kt`, `app/src/main/kotlin/dev/kestrel/app/commands/TextCommands.kt`, `app/src/main/kotlin/dev/kestrel/app/listen/Listening.kt`
- Test: `app/src/test/kotlin/dev/kestrel/app/commands/FocusReadingTest.kt` (new), `app/src/test/kotlin/dev/kestrel/app/listen/ListeningTest.kt`, `app/src/test/kotlin/dev/kestrel/app/orchestrator/OpenRoutingTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/commands/TextCommandsTest.kt`

**Interfaces:**
- Consumes: `SensitiveInput`, `SensitiveKind` (Task 2).
- Produces: `data class InputFocus(privateInput: SensitiveKind?, dictating: Boolean, typing: Boolean, front: String?)` with `InputFocus.NONE`; `class EventReading(dictates: (String) -> Boolean, focus: () -> InputFocus)` with `EventReading.NONE`; `Rules.next(state, event, reading: EventReading = EventReading.NONE)`; `Orchestrator(…, reading: EventReading = EventReading.NONE)`; `CommandRunner.focus(): InputFocus` in place of `privateInput()`; `FocusReading.of(snapshot, editing, typingPassword)`; `ListeningTexts.PRIVATE_FIELD`. Task 4 reads them.

Counts: `:app` JVM A₀ + 4 (FocusReadingTest 3, ListeningTest + 1).

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/kotlin/dev/kestrel/app/commands/FocusReadingTest.kt`:

```kotlin
package dev.kestrel.app.commands

import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What has the focus, from a snapshot (design spec, sections 9.7, 13.5 and 22.7.2), as the Orchestrator reads it per event. */
class FocusReadingTest {
    private val app = WindowSummary(1, WindowKind.APPLICATION, "com.example.mail", bounds = IntRect(0, 0, 1080, 2000), active = true, focused = true)
    private val keyboard = WindowSummary(2, WindowKind.INPUT_METHOD, "com.example.keyboard", bounds = IntRect(0, 1200, 1080, 2000), layer = 1)

    private fun element(key: String, editable: Boolean = true, focused: Boolean = false, hint: String? = null, password: Boolean = false, dataSensitive: Boolean = false) =
        ScreenElement(
            key = key, windowId = 1, packageName = "com.example.mail", bounds = IntRect(0, 100, 1080, 200), editable = editable,
            enabled = true, focused = focused, hint = hint, password = password, dataSensitive = dataSensitive,
        )

    private fun snapshot(vararg elements: ScreenElement, keyboardShows: Boolean = false) =
        ScreenSnapshot(0, listOfNotNull(app, keyboard.takeIf { keyboardShows }), elements.toList())

    private fun read(snapshot: ScreenSnapshot, editing: EditingState = EditingState(), typingPassword: Boolean = false) =
        FocusReading.of(snapshot, editing) { typingPassword }

    @Test
    fun aFocusedFieldOfEachSensitiveKindIsPrivateInputWithOrWithoutTheKeyboard() {
        assertEquals(SensitiveKind.PASSWORD, read(snapshot(element("p", focused = true, password = true))).privateInput)
        assertEquals(SensitiveKind.PASSWORD, read(snapshot(element("p", focused = true)), typingPassword = true).privateInput)
        assertEquals(SensitiveKind.CREDENTIAL, read(snapshot(element("c", focused = true, hint = "Card number"), keyboardShows = true)).privateInput)
        assertEquals(SensitiveKind.DATA_SENSITIVE, read(snapshot(element("d", focused = true, dataSensitive = true))).privateInput)
        assertEquals(SensitiveKind.DATA_SENSITIVE, read(snapshot(element("v", editable = false, focused = true, dataSensitive = true))).privateInput)
        // A sensitive field without the focus is no private input.
        assertEquals(null, read(snapshot(element("p", password = true), element("m", focused = true, hint = "Message"))).privateInput)
    }

    @Test
    fun dictationTypingAndTheAppInFrontAreRead() {
        val focused = read(snapshot(element("m", focused = true, hint = "Message"), keyboardShows = true))
        assertEquals(InputFocus(privateInput = null, dictating = true, typing = true, front = "com.example.mail"), focused)

        val stopped = EditingState().apply { stop(element("m", focused = true, hint = "Message")) }
        val hidden = read(snapshot(element("m", focused = true, hint = "Message")), editing = stopped)
        assertEquals(InputFocus(dictating = false, typing = false, front = "com.example.mail"), hidden)

        assertEquals(InputFocus(front = "com.example.mail"), read(snapshot(element("b", editable = false))))
    }

    @Test
    fun theTextFormNamesNoApp() {
        assertFalse(read(snapshot()).toString().contains("example"))
    }
}
```

In `ListeningTest.kt`, in the class `FakeRunner`, replace:

```kotlin
        var password = false
        var dictating = false
```

with:

```kotlin
        var focus = InputFocus.NONE
        var dictating = false
```

and replace:

```kotlin
        override fun privateInput() = password
```

with:

```kotlin
        override fun focus() = focus
```

In the test `whileAPasswordFieldHasTheFocusTheBarHidesWhatKestrelHeard`, replace `runner.password = true` with `runner.focus = InputFocus(privateInput = SensitiveKind.PASSWORD)`, and after that test add:

```kotlin
    // Design spec, sections 13.5 and 22.7.2: a credentials field and a data-sensitive element hide what Kestrel heard too.
    @Test
    fun whileACredentialsOrDataSensitiveFieldHasTheFocusTheBarSaysThatItIsPrivate() = runTest {
        val listening = listeningWithSession()
        runner.focus = InputFocus(privateInput = SensitiveKind.CREDENTIAL)

        listening.send(Event.Heard("four two four two", named = false))
        runCurrent()
        runner.focus = InputFocus(privateInput = SensitiveKind.DATA_SENSITIVE)
        listening.send(Event.Heard("my note", named = false))
        runCurrent()

        assertEquals(listOf(ListeningTexts.LISTENING, ListeningTexts.PRIVATE_FIELD, ListeningTexts.PRIVATE_FIELD), shown)
    }
```

Add the imports `dev.kestrel.app.orchestrator.InputFocus` and `dev.kestrel.safety.SensitiveKind` to `ListeningTest.kt` in their sorted places. Search the file for every other `runner.password` and replace it in the same way (`Select-String app\src\test\kotlin\dev\kestrel\app\listen\ListeningTest.kt -Pattern 'runner\.password'` must find none afterwards).

In `OpenRoutingTest.kt`, replace both:

```kotlin
            Rules.next(listening, heard("Open G mail")) { true }.effects.last(),
```

and:

```kotlin
            Rules.next(listening, heard("Open Gmail")) { true }.effects.last(),
```

with the same lines whose `{ true }` is `, EventReading(dictates = { true }))` inside the call: `Rules.next(listening, heard("Open G mail"), EventReading(dictates = { true })).effects.last(),` and `Rules.next(listening, heard("Open Gmail"), EventReading(dictates = { true })).effects.last(),`.

In `app/src/androidTest/kotlin/dev/kestrel/app/commands/TextCommandsTest.kt`, replace each of the three:

```kotlin
CommandTests.graph.commands.privateInput()
```

with:

```kotlin
CommandTests.graph.commands.focus().privateInput != null
```

- [ ] **Step 2: Run them, and see them fail**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest --tests dev.kestrel.app.commands.FocusReadingTest --tests dev.kestrel.app.listen.ListeningTest --tests dev.kestrel.app.orchestrator.OpenRoutingTest; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference 'InputFocus'`, `'FocusReading'`, `'EventReading'` and `'PRIVATE_FIELD'`.

- [ ] **Step 3: Write `InputFocus` and `EventReading`**

Create `app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt`:

```kotlin
package dev.kestrel.app.orchestrator

import dev.kestrel.safety.SensitiveKind

/**
 * What has the focus on the screen as the Orchestrator handles an event, from the screen layer's newest snapshot (design
 * spec, sections 9.7, 13.5 and 22.7.2): [privateInput], the kind of sensitive field or element that has the focus, or
 * null (Kestrel's one check `privateInput`); whether dictation is on for the focused field ([dictating]), also in a phone
 * number field; whether a text field has the focus while the keyboard shows ([typing]); and the app in front ([front]), by
 * its package, or null. Its text form never names the app.
 */
data class InputFocus(
    val privateInput: SensitiveKind? = null,
    val dictating: Boolean = false,
    val typing: Boolean = false,
    val front: String? = null,
) {
    override fun toString() = "InputFocus(privateInput=$privateInput, dictating=$dictating, typing=$typing, front=${front != null})"

    companion object {
        val NONE = InputFocus()
    }
}

/**
 * What the Rules read as the Orchestrator handles an event, without a binder call and without keeping a copy of the
 * executor's state (design spec, sections 9.5 and 22.7.2): whether dictation would type the words that it gets into the
 * focused field ([dictates], the routing's rule of section 9.5), and what has the focus ([focus]), both from the newest
 * snapshot. Each is read only where a rule needs it.
 */
class EventReading(
    val dictates: (String) -> Boolean = { false },
    val focus: () -> InputFocus = { InputFocus.NONE },
) {
    companion object {
        val NONE = EventReading()
    }
}
```

- [ ] **Step 4: Thread `reading` through the rules**

In `Rules.kt`, replace:

```kotlin
    /**
     * The step for [event] in [state]. [dictates] says whether dictation would type the words that it gets into the
     * focused field as the Orchestrator handles [event], by the rule by which the instant commands' text part types, from
     * the newest snapshot; the routing of a transcript reads it (section 9.5), so that the Rules keep no copy of the
     * executor's state.
     */
    fun next(state: State, event: Event, dictates: (String) -> Boolean = { false }): Step =
        countStops(
            event,
            switchVoices(state, silenceTimer(state, event, endLateAnswers(endFollowUp(state, withoutFollowUp(state, react(state, event, dictates)))))),
        )
```

with:

```kotlin
    /**
     * The step for [event] in [state]. [reading] reads, as the Orchestrator handles [event], whether dictation would type the
     * words that it gets into the focused field, by the rule by which the instant commands' text part types, and what has
     * the focus, both from the newest snapshot; the routing of a transcript reads the first (section 9.5), so that the
     * Rules keep no copy of the executor's state.
     */
    fun next(state: State, event: Event, reading: EventReading = EventReading.NONE): Step =
        countStops(
            event,
            switchVoices(state, silenceTimer(state, event, endLateAnswers(endFollowUp(state, withoutFollowUp(state, react(state, event, reading)))))),
        )
```

Then, in the rest of `Rules.kt`, make these replacements, each in every place where it occurs:

| Text | Replacement | Occurrences |
|---|---|---|
| `dictates: (String) -> Boolean` (a parameter of a private function) | `reading: EventReading` | 11 |
| `, dictates)` and `, dictates,` (an argument) | `, reading)` and `, reading,` | 25 |
| `command(state, event.text.trim(), dictates(event.text.trim()), shown, spokeAt)` | `command(state, event.text.trim(), reading, shown, spokeAt)` | 1 |
| `is Request.Other -> command(state, request.text, dictates(request.text), shown, spokeAt)` | `is Request.Other -> command(state, request.text, reading, shown, spokeAt)` | 1 |
| `return busy(counted, request.text, dictates(request.text), shown)` | `return busy(counted, request.text, reading, shown)` | 1 |

and replace the three functions `command`, `startCommand` and `busy` as follows. Replace:

```kotlin
    private fun command(state: State, text: String, dictating: Boolean, shown: Effect, spokeAt: Long?): Step {
```

with:

```kotlin
    private fun command(state: State, text: String, reading: EventReading, shown: Effect, spokeAt: Long?): Step {
```

and its last line `return startCommand(fresh, text, dictating, shown, spokeAt)` with `return startCommand(fresh, text, reading, shown, spokeAt)`; replace:

```kotlin
    private fun startCommand(state: State, text: String, dictating: Boolean, shown: Effect, spokeAt: Long?): Step {
        val parsed = InstantRouting.route(text, state.apps, dictating)?.command ?: return Step(state, listOf(shown))
```

with:

```kotlin
    private fun startCommand(state: State, text: String, reading: EventReading, shown: Effect, spokeAt: Long?): Step {
        val parsed = InstantRouting.route(text, state.apps, reading.dictates(text))?.command ?: return Step(state, listOf(shown))
```

and replace:

```kotlin
    private fun busy(state: State, text: String, dictatingNow: Boolean, shown: Effect): Step {
        val parsed = InstantRouting.route(text, state.apps, dictatingNow)?.command
```

with:

```kotlin
    private fun busy(state: State, text: String, reading: EventReading, shown: Effect): Step {
        val parsed = InstantRouting.route(text, state.apps, reading.dictates(text))?.command
```

Check: `Select-String app\src\main\kotlin\dev\kestrel\app\orchestrator\Rules.kt -Pattern '\bdictates\b|dictatingNow|dictating: Boolean'` finds only `reading.dictates(` twice and the comment `the owner dictates` of the `recognition` property.

- [ ] **Step 5: The Orchestrator takes the reading**

In `Orchestrator.kt`, replace:

```kotlin
 * step's effects run; the debug hooks of plan 4D read it, and a failure in it goes to [onError]. [dictates] says, as an
 * event is handled, whether dictation would type the words that it gets into the focused field, which the routing of a
 * transcript reads (section 9.5); it runs on the Orchestrator's coroutine, so it must return quickly and must not throw.
```

with:

```kotlin
 * step's effects run; the debug hooks of plan 4D read it, and a failure in it goes to [onError]. [reading] reads, as an
 * event is handled, whether dictation would type the words that it gets into the focused field, which the routing of a
 * transcript reads (section 9.5), and what has the focus (section 22.7.2); it runs on the Orchestrator's coroutine, so it
 * must return quickly and must not throw.
```

replace `    private val dictates: (String) -> Boolean = { false },` with `    private val reading: EventReading = EventReading.NONE,`, and replace `        val step = Rules.next(before, event, dictates)` with `        val step = Rules.next(before, event, reading)`.

- [ ] **Step 6: `FocusReading`, and `focus()` in place of `privateInput()`**

Create `app/src/main/kotlin/dev/kestrel/app/commands/FocusReading.kt`:

```kotlin
package dev.kestrel.app.commands

import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.safety.SensitiveInput
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree

/**
 * What has the focus in a snapshot (design spec, sections 9.7, 13.5 and 22.7.2), as a pure function, so that JVM tests
 * check it on made-up snapshots. `privateInput`, Kestrel's one check of private input: the focused text field holds a
 * password, by its node, by [EditingState]'s memory of a field that showed its password, or because the input that its
 * app started last has a password's type ([typingPassword], for the field's package); or it is a field of the credentials
 * category by its names; or the focused element marks itself as data-sensitive ([SensitiveInput]). Dictation is read
 * without changing [editing]'s state.
 */
internal object FocusReading {
    fun of(snapshot: ScreenSnapshot, editing: EditingState, typingPassword: (String?) -> Boolean): InputFocus {
        val field = TextFields.focused(snapshot)
        return InputFocus(
            privateInput = privateInput(snapshot, field, editing, typingPassword),
            dictating = editing.dictatingField(snapshot) != null,
            typing = field != null && TextFields.keyboardShows(snapshot),
            front = ScreenTree.frontWindow(snapshot)?.packageName,
        )
    }

    private fun privateInput(snapshot: ScreenSnapshot, field: ScreenElement?, editing: EditingState, typingPassword: (String?) -> Boolean): SensitiveKind? {
        if (field != null && editing.hides(field, typingPassword(field.packageName))) return SensitiveKind.PASSWORD
        field?.let(SensitiveInput::of)?.let { return it }
        return snapshot.elements.firstOrNull { it.focused && it.dataSensitive }?.let { SensitiveKind.DATA_SENSITIVE }
    }
}
```

In `CommandRunner.kt`, add `import dev.kestrel.app.orchestrator.InputFocus` after `import dev.kestrel.app.settings.SettingsPage`, and replace:

```kotlin
    /**
     * Whether a password field has the focus, so that the feedback bar must not show what Kestrel heard (section 13.5).
     * The controller's thread calls it before each transcript is shown, so it makes no binder call.
     */
    fun privateInput(): Boolean

    /**
     * Whether dictation would type [spoken] into the focused field (design spec, sections 9.5 and 9.7), by the rule by
     * which it types, from the newest snapshot, as [privateInput] reads it; the routing of each transcript reads it, and
     * it makes no binder call.
     */
    fun dictates(spoken: String): Boolean
```

with:

```kotlin
    /**
     * What has the focus, from the newest snapshot (design spec, sections 9.7, 13.5 and 22.7.2): above all
     * `privateInput`, the one check by which the feedback bar never shows what Kestrel heard and no "Ask Kestrel?" offer
     * stands. The controller's thread calls it as the Orchestrator handles each event and before each transcript is shown,
     * so it makes no binder call.
     */
    fun focus(): InputFocus

    /**
     * Whether dictation would type [spoken] into the focused field (design spec, sections 9.5 and 9.7), by the rule by
     * which it types, from the newest snapshot, as [focus] reads it; the routing of each transcript reads it, and it makes
     * no binder call.
     */
    fun dictates(spoken: String): Boolean
```

and replace:

```kotlin
    /** Whether a password field has the focus, as [CommandRunner.privateInput] asks; it makes no binder call. */
    fun privateInput(): Boolean = false
```

with:

```kotlin
    /** What has the focus, as [CommandRunner.focus] asks; only the text part knows, and it makes no binder call. */
    fun focus(): InputFocus = InputFocus.NONE
```

In `InstantCommands.kt`, add `import dev.kestrel.app.orchestrator.InputFocus` in its sorted place and replace:

```kotlin
    override fun privateInput(): Boolean = text.privateInput() || phone.privateInput() || screen.privateInput()
```

with:

```kotlin
    override fun focus(): InputFocus = text.focus()
```

In `TextCommands.kt`, add `import dev.kestrel.app.orchestrator.InputFocus` in its sorted place and replace:

```kotlin
    // The controller's thread asks before it shows each transcript, so this reads only the newest snapshot that was
    // built and what Kestrel's input method holds, never the screen (design D2). A password that already shows has lost
    // its node's flag, but its input keeps the password's type.
    override fun privateInput(): Boolean {
        val screen = environment.screen() ?: return false
        val snapshot = screen.snapshots.latest()?.snapshot ?: return false
        val field = TextFields.focused(snapshot) ?: return false
        return editing.hides(field, screen.text.typingPassword(field.packageName))
    }
```

with:

```kotlin
    // The controller's thread asks as the Orchestrator handles each event and before it shows each transcript, so this
    // reads only the newest snapshot that was built and what Kestrel's input method holds, never the screen (design D2).
    // A password that already shows has lost its node's flag, but its input keeps the password's type.
    override fun focus(): InputFocus {
        val screen = environment.screen() ?: return InputFocus.NONE
        val snapshot = screen.snapshots.latest()?.snapshot ?: return InputFocus.NONE
        return FocusReading.of(snapshot, editing, screen.text::typingPassword)
    }
```

and replace the comment `// As privateInput, from the newest snapshot that was built and what Kestrel's input method holds, for the routing of` with `// As focus(), from the newest snapshot that was built and what Kestrel's input method holds, for the routing of`.

- [ ] **Step 7: Listening reads the focus, and the bar names the private field**

In `Listening.kt`, in `ListeningTexts`, after `    const val PRIVATE_INPUT = "Typing in a password field."` add:

```kotlin

    /** A field of the credentials category or a data-sensitive element has the focus (sections 13.5 and 22.7.2). */
    const val PRIVATE_FIELD = "Typing in a private field."
```

replace `        dictates = ::dictates,` (in the Orchestrator's construction) with `        reading = EventReading(::dictates, ::focus),`, and after the function `dictates` (which ends with `        false\n    }` after `report("Checking for dictation", e)`) add:

```kotlin

    // What has the focus, as the Orchestrator handles each event (section 22.7.2), read as dictates is.
    private fun focus(): InputFocus = try {
        commands.focus()
    } catch (e: Exception) {
        report("Reading the focus", e)
        InputFocus.NONE
    }
```

replace:

```kotlin
        // Section 13.5: while a password field has the focus, the bar never shows what Kestrel heard.
        is Feedback.Heard -> if (privateInput()) ListeningTexts.PRIVATE_INPUT else feedback.text
```

with:

```kotlin
        // Sections 13.5 and 22.7.2: while privateInput is true, the bar never shows what Kestrel heard.
        is Feedback.Heard -> when (privateInput()) {
            null -> feedback.text
            SensitiveKind.PASSWORD -> ListeningTexts.PRIVATE_INPUT
            SensitiveKind.CREDENTIAL, SensitiveKind.DATA_SENSITIVE -> ListeningTexts.PRIVATE_FIELD
        }
```

and replace:

```kotlin
    private fun privateInput(): Boolean = try {
        commands.privateInput()
    } catch (e: Exception) {
        report("Checking for a password field", e)
        false
    }
```

with:

```kotlin
    // Kestrel's one check of private input (sections 13.5 and 22.7.2), from what has the focus.
    private fun privateInput(): SensitiveKind? = focus().privateInput
```

Add the imports `dev.kestrel.app.orchestrator.InputFocus`, `dev.kestrel.app.orchestrator.EventReading` and `dev.kestrel.safety.SensitiveKind` to `Listening.kt` in their sorted places.

- [ ] **Step 8: Run `:app`'s JVM tests and build the device tests**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :app:assembleDebugAndroidTest; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`; A₀ + 4 tests, all passing, among them `FocusReadingTest`'s three and `ListeningTest#whileACredentialsOrDataSensitiveFieldHasTheFocusTheBarSaysThatItIsPrivate`; the device tests compile.

- [ ] **Step 9: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt app/src/main/kotlin/dev/kestrel/app/commands/FocusReading.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/Orchestrator.kt app/src/main/kotlin/dev/kestrel/app/commands/CommandRunner.kt app/src/main/kotlin/dev/kestrel/app/commands/InstantCommands.kt app/src/main/kotlin/dev/kestrel/app/commands/TextCommands.kt app/src/main/kotlin/dev/kestrel/app/listen/Listening.kt app/src/test/kotlin/dev/kestrel/app/commands/FocusReadingTest.kt app/src/test/kotlin/dev/kestrel/app/listen/ListeningTest.kt app/src/test/kotlin/dev/kestrel/app/orchestrator/OpenRoutingTest.kt app/src/androidTest/kotlin/dev/kestrel/app/commands/TextCommandsTest.kt
git commit -m "app: the Orchestrator reads what has the focus once per event, and privateInput names passwords, credentials fields and data-sensitive elements (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 4: The offer in the Orchestrator's rules, and Listening's part of it

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferRules.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferAnswers.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/AnswerWords.kt`, `app/src/main/kotlin/dev/kestrel/app/listen/OfferCards.kt`
- Modify: `app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/Orchestrator.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt`, `app/src/main/kotlin/dev/kestrel/app/orchestrator/VoiceAnswers.kt`, `app/src/main/kotlin/dev/kestrel/app/listen/Listening.kt`, `app/src/main/kotlin/dev/kestrel/app/listen/ListeningOptions.kt`, `app/src/main/kotlin/dev/kestrel/app/listen/OwnedBar.kt`, `core/safety/src/main/kotlin/dev/kestrel/safety/AgentFreeApps.kt`
- Test: `app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferRulesTest.kt` (new), `app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferAnswersTest.kt` (new), `app/src/test/kotlin/dev/kestrel/app/orchestrator/OrchestratorTest.kt`, `app/src/test/kotlin/dev/kestrel/app/listen/ListeningTest.kt`

**Interfaces:**
- Consumes: `Route`, `TaskPhrase` (Task 1); `InputFocus`, `EventReading`, `SensitiveKind` (Tasks 2 and 3).
- Produces: `Work.OFFERING`; `State.offerToAsk`, `agentFree` (an `AgentFreeApps`), `otherAudio`, `offers`, `offer`, `candidate`, `offerPause`; `Offer` with its `deadline`, `OfferNote`, `OfferBar`, `OfferExclusion`; `Event.OfferTimedOut`, `OfferAnswered`, `OfferTouched`, `OfferPauseEnded`, `ScreenSettled`, `OtherAudio`, `AgentFree`, and `Event.Options.offerToAsk`; `Feedback.Offer` with the milliseconds left; `Effect.ShowOffer`, `EndOffer`, `NoteOffer`, `TimeOffer(deadline, answering)`, `TimeOfferPause`; `OfferRules.MILLIS` and `PAUSE_MILLIS`; `EventReading.now`; `AnswerWords.phrase`; `OfferAnswers.read(text, named, request)`; the port `OfferCards` with `OfferCards.NONE`; `Listening(…, offers, noteOffer, uptime)`; `ListeningOptions.offerToAsk`; `BarOwner.Offer`; `ListeningTexts.offer`; `AgentFreeApps` as a data class. Tasks 5 to 9 read them.

Counts: `:app` JVM A₀ + 4 + 24 (OfferRulesTest 19, OfferAnswersTest 2, OrchestratorTest + 1, ListeningTest + 2).

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferAnswersTest.kt`:

```kotlin
package dev.kestrel.app.orchestrator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The answers to the "Ask Kestrel?" offer (design spec, section 22.7.2), with the name as section 8.3 reads it. */
class OfferAnswersTest {
    private fun read(text: String) = OfferAnswers.read(text, named = false, checkNotNull(Requests.read(text, spotted = false)))

    @Test
    fun theNameAcceptsAndAnUnnamedYesOnlyAsksForIt() {
        for (said in listOf("Kestrel, yes.", "Kestrel, ask.", "Kestrel, yes please", "Kestral, ask")) {
            assertEquals(said, OfferAnswer.ACCEPT, read(said))
        }
        // A name that does not start the utterance is no name (section 8.3): "Yes, Kestrel." is an unnamed yes.
        for (said in listOf("Yes.", "Ask.", "Yes please.", "Do it.", "Go ahead.", "OK, yes", "Yes, Kestrel.")) {
            assertEquals(said, OfferAnswer.NEEDS_NAME, read(said))
        }
    }

    @Test
    fun noDismissCancelAndStopEndItWithOrWithoutTheNameAndOtherWordsAreNoAnswer() {
        for (said in listOf("No.", "No thanks.", "No, thank you.", "Dismiss.", "Cancel.", "Stop.", "Kestrel, no.", "Kestrel, stop.")) {
            assertEquals(said, OfferAnswer.DISMISS, read(said))
        }
        for (said in listOf("Kestrel, go ahead.", "Kestrel.", "Open the weather.", "Kestrel, open the weather.")) {
            assertNull(said, read(said))
        }
    }
}
```

Create `app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferRulesTest.kt`:

```kotlin
package dev.kestrel.app.orchestrator

import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.Outcome
import dev.kestrel.commands.TaskPhrase
import dev.kestrel.commands.WorkProfile
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.SensitiveKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "Ask Kestrel?" offer in the Orchestrator's rules (design spec, section 22.7.2): its trigger, every exclusion and its
 * three checks, every way in which it ends, the 10 s pause, the named acceptance as a spoken command, and that no text
 * form shows its words.
 */
class OfferRulesTest {
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    private val listening = State(mode = Mode.LISTENING, apps = InstalledApps(listOf(App("Gmail"), App("Clock")), WorkProfile.ABSENT))
    private val phrase = "Open Gmail and find emails from Turkish Airlines"

    // Shown at 0 on the rules' clock, so its deadline is 8 s later.
    private val offer = Offer(1, TaskPhrase(Command.Bare.of(phrase), TaskPhrase.Kind.APP_AND_TASK), deadline = 8_000)

    private fun heard(text: String, named: Boolean = false) = Event.Heard(text, named = named)

    private fun next(state: State, event: Event, focus: InputFocus = InputFocus.NONE, now: Long = 0) =
        Rules.next(state, event, EventReading(focus = { focus }, now = { now }))

    private fun ignored(command: Int) = Event.CommandEnded(command, CommandResult(Outcome.IGNORED))

    // The phrase, routed and run as bare speech that acted on nothing at [now]: the offer stands, unless an exclusion holds.
    private fun offered(state: State = listening, text: String = phrase, focus: InputFocus = InputFocus.NONE, now: Long = 0): Step {
        val routed = next(state, heard(text), focus, now)
        return next(routed.state, ignored(routed.state.command), focus, now)
    }

    private val standing: State get() = offered().state

    private fun assertEnded(name: String, step: Step, note: OfferNote) {
        assertNull(name, step.state.offer)
        assertTrue(name, Effect.EndOffer(1) in step.effects)
        assertTrue(name, Effect.NoteOffer(note) in step.effects)
        assertFalse(name, step.effects.any { it is Effect.Converse })
    }

    @Test
    fun aTaskPhraseRunsAsBareSpeechAndTheOfferShowsWhenItActedOnNothing() {
        val routed = next(listening, heard(phrase))
        assertEquals(Effect.RunCommand(1, Command.Bare.of(phrase), phrase), routed.effects.last())
        assertEquals(offer.phrase, routed.state.candidate)

        val step = next(routed.state, ignored(1))

        assertEquals(Work.OFFERING, step.state.work)
        assertEquals(offer, step.state.offer)
        assertNull(step.state.candidate)
        assertEquals(
            listOf(Effect.ShowOffer(offer), Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.ASK)), Effect.TimeOffer(8_000), Effect.NoteOffer(OfferNote.SHOWN)),
            step.effects,
        )
        assertEquals(TaskPhrase.Kind.NO_APP, offered(text = "Open the email from Turkish Airlines").state.offer?.phrase?.kind)
    }

    @Test
    fun aPhraseThatActedOrSaidOrShowedSomethingGetsNoOffer() {
        val routed = next(listening, heard(phrase)).state
        for (result in listOf(
            CommandResult(Outcome.DONE), CommandResult(Outcome.FAILED, say = "The command failed."),
            CommandResult(Outcome.IGNORED, show = "Shown"), CommandResult(Outcome.CANCELLED),
        )) {
            val step = next(routed, Event.CommandEnded(1, result))
            assertNull(result.toString(), step.state.offer)
            assertFalse(result.toString(), step.effects.any { it is Effect.ShowOffer })
        }
        // A short phrase that names no app is no task phrase.
        assertNull(next(listening, heard("Open Quorbex Zyntal.")).state.candidate)
    }

    @Test
    fun everyExclusionAtTheRouteLeavesThePhraseBareSpeechWithoutAnOffer() {
        val cases = listOf(
            "the switch is off" to (listening.copy(offerToAsk = false) to InputFocus.NONE),
            "a password field" to (listening to InputFocus(privateInput = SensitiveKind.PASSWORD)),
            "a credentials field" to (listening to InputFocus(privateInput = SensitiveKind.CREDENTIAL)),
            "a data-sensitive element" to (listening to InputFocus(privateInput = SensitiveKind.DATA_SENSITIVE)),
            "dictation" to (listening to InputFocus(dictating = true)),
            "a text field with the keyboard" to (listening to InputFocus(typing = true)),
            "an agent-free app" to (listening.copy(agentFree = AgentFreeApps(added = setOf("com.example.bank"))) to InputFocus(front = "com.example.bank")),
            "Kestrel's own screen" to (listening to InputFocus(front = "dev.kestrel")),
            "the 10 s pause" to (listening.copy(offerPause = 7) to InputFocus.NONE),
            "Kestrel's own request" to (listening.copy(conversation = VoiceView(open = true, ownRequest = true)) to InputFocus.NONE),
            "a goal handed over" to (listening.copy(conversation = VoiceView(open = true, goal = GoalPhase.HANDED_OVER)) to InputFocus.NONE),
            "a blocked microphone" to (listening.copy(micBusy = true) to InputFocus.NONE),
        )
        for ((name, case) in cases) {
            val (state, focus) = case
            val routed = next(state, heard(phrase), focus)
            assertEquals(name, Command.Bare.of(phrase), (routed.effects.last() as Effect.RunCommand).parsed)
            assertNull(name, routed.state.candidate)
            assertNull(name, next(routed.state, ignored(routed.state.command), focus).state.offer)
        }
    }

    @Test
    fun theExclusionsAreCheckedAgainRightBeforeTheOfferShows() {
        val routed = next(listening, heard(phrase)).state
        for (focus in listOf(InputFocus(dictating = true), InputFocus(privateInput = SensitiveKind.PASSWORD), InputFocus(typing = true))) {
            assertNull(focus.toString(), next(routed, ignored(1), focus).state.offer)
        }
        assertNull(next(routed.copy(offerToAsk = false), ignored(1)).state.offer)
    }

    @Test
    fun kestrelYesOrAskAcceptsAsASpokenCommandWhoseRequestIsThePhrase() {
        for (said in listOf("Kestrel, yes", "Kestrel, ask please")) {
            val yes = heard(said, named = true)
            val step = next(standing, yes)

            assertEquals(said, Work.IDLE, step.state.work)
            assertNull(said, step.state.offer)
            assertNull(said, step.state.offerPause)
            assertEquals(
                said,
                listOf(Effect.EndOffer(1), Effect.NoteOffer(OfferNote.ACCEPTED), Effect.Show(Feedback.Heard(said)), Effect.Converse(InputIntent.Command(phrase), yes)),
                step.effects,
            )
        }
        assertEquals(
            listOf(Effect.EndOffer(1), Effect.NoteOffer(OfferNote.ACCEPTED), Effect.Converse(InputIntent.Command(phrase), null)),
            next(standing, Event.OfferAnswered(1, ask = true)).effects,
        )
    }

    @Test
    fun anExclusionAtTheAcceptanceEndsTheOfferAndAsksNothing() {
        assertEnded("a sensitive field", next(standing, heard("Kestrel, yes", named = true), InputFocus(privateInput = SensitiveKind.CREDENTIAL)), OfferNote.ENDED)
        assertEnded("the card with the keyboard up", next(standing, Event.OfferAnswered(1, ask = true), InputFocus(typing = true)), OfferNote.ENDED)
    }

    @Test
    fun anUnnamedYesLeavesTheOfferStandingAndTheBarAsksForTheName() {
        for (said in listOf("yes", "Yes please.", "ask", "Do it.", "Go ahead.")) {
            val step = next(standing, heard(said))

            assertEquals(said, Work.OFFERING, step.state.work)
            assertEquals(said, offer, step.state.offer)
            assertEquals(said, listOf(Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.NEEDS_NAME)), Effect.TimeOffer(8_000)), step.effects)
        }
    }

    @Test
    fun aStrayKestrelYesWithoutAnOfferGoesToTheConversationAsEveryCommandDoes() {
        val yes = heard("Kestrel, yes", named = true)

        assertEquals(Effect.Converse(InputIntent.Command("yes"), yes), next(listening, yes).effects.last())
        assertEquals(Step(listening), next(listening, Event.OfferAnswered(1, ask = true)))
    }

    @Test
    fun whileAnotherAppsAudioPlaysOnlyTheCardsAskAccepts() {
        val playing = standing.copy(otherAudio = true)

        val named = next(playing, heard("Kestrel, yes", named = true))

        assertEquals(offer, named.state.offer)
        assertEquals(listOf(Effect.Show(Feedback.Offer(offer, 8_000, OfferBar.BUTTON_ONLY)), Effect.TimeOffer(8_000)), named.effects)
        assertEquals(Effect.Converse(InputIntent.Command(phrase), null), next(named.state, Event.OfferAnswered(1, ask = true)).effects.last())
    }

    @Test
    fun noDismissCancelStopAndTheCardsDismissEndItWithoutAskingAndStartThePause() {
        for ((said, named) in listOf("no" to false, "No thanks." to false, "Kestrel, no" to true, "dismiss" to false, "cancel" to false, "stop" to false, "Kestrel, stop" to true)) {
            val step = next(standing, heard(said, named))
            assertEnded(said, step, OfferNote.DISMISSED)
            assertEquals(said, 1, step.state.offerPause)
            assertTrue(said, Effect.TimeOfferPause in step.effects)
        }
        assertEnded("the card's Dismiss", next(standing, Event.OfferAnswered(1, ask = false)), OfferNote.DISMISSED)
    }

    @Test
    fun theTimeoutAndATouchElsewhereEndItAndAStaleOneChangesNothing() {
        assertEnded("the timeout", next(standing, Event.OfferTimedOut(1)), OfferNote.TIMED_OUT)
        assertEnded("a touch", next(standing, Event.OfferTouched(1)), OfferNote.ENDED)
        assertEquals(Step(standing), next(standing, Event.OfferTimedOut(2)))
        assertEquals(Step(standing), next(standing, Event.OfferTouched(2)))
    }

    @Test
    fun anyOtherUtteranceEndsTheOfferAndIsRoutedAsWithoutIt() {
        val named = heard("Kestrel, open the weather", named = true)
        val step = next(standing, named)
        assertNull(step.state.offer)
        assertTrue(Effect.NoteOffer(OfferNote.ENDED) in step.effects)
        assertEquals(Effect.Converse(InputIntent.Command("open the weather"), named), step.effects.last())

        val scroll = next(standing, heard("Scroll down."))
        assertNull(scroll.state.offer)
        assertTrue(scroll.effects.last() is Effect.RunCommand)

        // Another task phrase runs as bare speech, and the pause keeps its own offer back.
        val other = next(standing, heard("Open the email from Turkish Airlines"))
        assertNull(other.state.candidate)
        assertNull(next(other.state, ignored(other.state.command)).state.offer)
    }

    @Test
    fun aChangeThatMakesAnExclusionTrueEndsTheStandingOfferAtOnce() {
        val changes = listOf(
            "a sensitive field" to (Event.ScreenSettled to InputFocus(privateInput = SensitiveKind.PASSWORD)),
            "a text field with the keyboard" to (Event.ScreenSettled to InputFocus(typing = true)),
            "dictation" to (Event.ScreenSettled to InputFocus(dictating = true)),
            "an agent-free app" to (Event.ScreenSettled to InputFocus(front = "dev.kestrel")),
            "a goal" to (Event.ConversationChanged(VoiceView(open = true, goal = GoalPhase.ACTING)) to InputFocus.NONE),
            "a question" to (Event.ChannelAsks(4, "Send it?", QuestionKind.CONFIRM) to InputFocus.NONE),
            "a pause" to (Event.Pause to InputFocus.NONE),
            "the screen off" to (Event.Screen(on = false) to InputFocus.NONE),
            "a call" to (Event.CallState(CallState.RINGING) to InputFocus.NONE),
            "a blocked microphone" to (Event.MicBusy(busy = true) to InputFocus.NONE),
            "the switch" to (Event.Options(WakeUpMode.RESUME, pauseAfterSilence = false, callCommands = false, offerToAsk = false) to InputFocus.NONE),
            "the assistant gesture" to (Event.Assist(emptyList()) to InputFocus.NONE),
        )
        for ((name, change) in changes) {
            val (event, focus) = change
            assertEnded(name, next(standing, event, focus), OfferNote.ENDED)
        }
        val off = next(standing, Event.TurnOff)
        assertEnded("off", off, OfferNote.ENDED)
        assertNull(off.state.offerPause)
    }

    @Test
    fun theTenSecondPauseHoldsTheNextOfferBackUntilItEnds() {
        val dismissed = next(standing, heard("no")).state

        assertNull(offered(dismissed).state.offer)
        assertEquals(1, next(dismissed, Event.OfferPauseEnded(0)).state.offerPause)
        val again = next(dismissed, Event.OfferPauseEnded(1)).state
        assertNull(again.offerPause)
        assertEquals(2, offered(again).state.offer?.number)
    }

    // Section 22.7.2: the deadline is the moment that the offer showed plus 8 s, and the bar starts from it.
    @Test
    fun theOfferHasOneDeadlineEightSecondsAfterItShowed() {
        val step = offered(now = 1_000)
        val shown = checkNotNull(step.state.offer)

        assertEquals(9_000, shown.deadline)
        assertTrue(Effect.TimeOffer(9_000) in step.effects)
        assertTrue(Effect.Show(Feedback.Offer(shown, 8_000, OfferBar.ASK)) in step.effects)
    }

    // An utterance that starts before the deadline may finish, but nothing moves the deadline: no utterance without words,
    // and no transcript that keeps the offer, which ends at once as timed out when the deadline has passed.
    @Test
    fun anAnswerThatStartedInTimeMayFinishAndNothingMovesTheDeadline() {
        assertEquals(listOf(Effect.TimeOffer(8_000, answering = true)), next(standing, Event.Speaking, now = 7_000).effects)
        val nothing = next(standing, Event.NothingHeard, now = 5_000)
        assertEquals(listOf(Effect.TimeOffer(8_000)), nothing.effects)
        assertEquals(offer, nothing.state.offer)
        assertEnded("nothing heard after the deadline", next(standing, Event.NothingHeard, now = 8_500), OfferNote.TIMED_OUT)

        val early = next(standing, heard("yes"), now = 5_000)
        assertEquals(listOf(Effect.Show(Feedback.Offer(offer, 3_000, OfferBar.NEEDS_NAME)), Effect.TimeOffer(8_000)), early.effects)
        assertEnded("an unnamed yes after the deadline", next(standing, heard("yes"), now = 9_000), OfferNote.TIMED_OUT)
        val playing = standing.copy(otherAudio = true)
        assertEnded("a named yes during audio after the deadline", next(playing, heard("Kestrel, yes", named = true), now = 9_000), OfferNote.TIMED_OUT)
    }

    // "Kestrel" on its own is another utterance: it ends the offer and waits for a command, and the "yes" after it is the
    // command "yes", as without an offer, never an acceptance (the plan's decision).
    @Test
    fun kestrelAloneEndsTheOfferAndTheYesAfterItIsACommandOfItsOwn() {
        val name = next(standing, heard("Kestrel", named = true))
        assertNull(name.state.offer)
        assertTrue(Effect.NoteOffer(OfferNote.ENDED) in name.effects)
        assertEquals(Work.AWAITING_TASK, name.state.work)
        assertTrue(Effect.Say(Reply.Yes) in name.effects)

        val yes = heard("yes")
        val step = next(name.state, yes)

        assertEquals(Effect.Converse(InputIntent.Command("yes"), yes), step.effects.last())
        assertFalse(Effect.NoteOffer(OfferNote.ACCEPTED) in step.effects)
    }

    @Test
    fun noTextFormShowsTheWords() {
        val routed = next(listening, heard(phrase)).state
        for (printed in listOf(standing.toString(), routed.toString(), offer.toString(), Effect.ShowOffer(offer).toString(), Feedback.Offer(offer, 8_000, OfferBar.ASK).toString())) {
            assertFalse(printed, "Turkish" in printed)
        }
    }

    @Test
    fun theSwitchTheAgentFreeAppsAndTheOtherAudioReachTheState() {
        val bank = AgentFreeApps(added = setOf("com.example.bank"))

        assertFalse(next(listening, Event.Options(WakeUpMode.RESUME, pauseAfterSilence = false, callCommands = false, offerToAsk = false)).state.offerToAsk)
        assertEquals(bank, next(listening, Event.AgentFree(bank)).state.agentFree)
        assertTrue(next(listening, Event.OtherAudio(playing = true)).state.otherAudio)
        assertFalse("bank" in Event.AgentFree(bank).toString())
        assertTrue(State().agentFree.isAgentFree("dev.kestrel"))
    }
}
```

In `OrchestratorTest.kt`, add the imports `dev.kestrel.commands.CommandResult`, `dev.kestrel.commands.InstalledApp`, `dev.kestrel.commands.InstalledApps`, `dev.kestrel.commands.Outcome`, `dev.kestrel.commands.WorkProfile` and `org.junit.Assert.assertNull` in their sorted places, and add this test and class at the end of the class body:

```kotlin
    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp

    // Design spec, section 22.7.2: the offer ends 8 s after it showed, even when an utterance started in its time finishes
    // as an unnamed "yes"; the pause after its end lasts 10 s.
    @Test
    fun anOfferEndsEightSecondsAfterItShowedWhateverIsHeardAndItsPauseTenSecondsLater() = runTest {
        val orchestrator = Orchestrator(
            backgroundScope, { performed += it }, { errors += it },
            reading = EventReading(now = { testScheduler.currentTime }),
        )
        orchestrator.send(Event.Toggle)
        orchestrator.send(Event.Apps(InstalledApps(listOf(App("Gmail")), WorkProfile.ABSENT)))
        orchestrator.send(Event.Heard("Open Gmail and find emails from Turkish Airlines", named = false))
        runCurrent()
        orchestrator.send(Event.CommandEnded(orchestrator.state.value.command, CommandResult(Outcome.IGNORED)))
        runCurrent()
        assertEquals(Work.OFFERING, orchestrator.state.value.work)

        advanceTimeBy(3_000)
        orchestrator.send(Event.Speaking)
        runCurrent()
        advanceTimeBy(1_000)
        orchestrator.send(Event.Heard("yes", named = false))
        runCurrent()
        assertTrue(Effect.Show(Feedback.Offer(checkNotNull(orchestrator.state.value.offer), 4_000, OfferBar.NEEDS_NAME)) in performed)

        advanceTimeBy(3_998)
        runCurrent()
        assertEquals(Work.OFFERING, orchestrator.state.value.work)
        advanceTimeBy(3)
        runCurrent()
        assertEquals(Work.IDLE, orchestrator.state.value.work)
        assertTrue(Effect.NoteOffer(OfferNote.TIMED_OUT) in performed)
        assertEquals(1, orchestrator.state.value.offerPause)

        advanceTimeBy(10_001)
        runCurrent()
        assertNull(orchestrator.state.value.offerPause)
    }
        assertTrue(Effect.NoteOffer(OfferNote.TIMED_OUT) in performed)
        assertEquals(1, orchestrator.state.value.offerPause)

        advanceTimeBy(10_001)
        runCurrent()
        assertNull(orchestrator.state.value.offerPause)
    }
```

In `ListeningTest.kt`, add these fields after `private val storedOptions = MutableStateFlow(ListeningOptions())`:

```kotlin
    private val offerCards = RecordingOffers()
    private val notes = mutableListOf<OfferNote>()
```

add the class after the class `FakeRunner`:

```kotlin
    private class RecordingOffers : OfferCards {
        val shown = mutableListOf<Pair<Int, String>>()
        val ended = mutableListOf<Int>()

        override fun show(offer: Int, phrase: String) {
            shown += offer to phrase
        }

        override fun end(offer: Int) {
            ended += offer
        }
    }
```

in the helper `TestScope.listening(…)`, replace `        enginesClosed = { released += log.toList() },` with:

```kotlin
        enginesClosed = { released += log.toList() },
        offers = offerCards,
        noteOffer = { notes += it },
        uptime = { testScheduler.currentTime },
```

and add these two tests after `whileACredentialsOrDataSensitiveFieldHasTheFocusTheBarSaysThatItIsPrivate`:

```kotlin
    // Design spec, section 22.7.2: the offer shows its card and the seconds left to its one deadline, an unnamed "yes"
    // asks for the name with the seconds that are still left, and "Kestrel, yes" gives the phrase to the conversation as a
    // spoken command.
    @Test
    fun anOfferShowsItsCardAndItsSecondsAndKestrelYesGivesItsPhraseToTheConversation() = runTest {
        val listening = listeningWithSession()
        val inputs = mutableListOf<OwnerInput>()
        listening.converse = { inputs += it }
        listening.send(Event.Apps(InstalledApps(listOf(Named("Gmail")), WorkProfile.ABSENT)))
        runner.action = { CommandResult(Outcome.IGNORED) }
        val phrase = "Open Gmail and find emails from Turkish Airlines"

        listening.send(Event.Heard(phrase, named = false))
        runCurrent()
        assertEquals(listOf(1 to phrase), offerCards.shown)
        assertEquals(ListeningTexts.offer(OfferBar.ASK, phrase, 8), shown.last())
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(ListeningTexts.offer(OfferBar.ASK, phrase, 7), shown.last())
        advanceTimeBy(2_000)
        listening.send(Event.Heard("yes", named = false))
        runCurrent()
        assertEquals(ListeningTexts.offer(OfferBar.NEEDS_NAME, phrase, 5), shown.last())
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(ListeningTexts.offer(OfferBar.NEEDS_NAME, phrase, 4), shown.last())

        listening.send(Event.Heard("Kestrel, yes", named = true))
        runCurrent()

        assertEquals(listOf(1), offerCards.ended)
        assertEquals(listOf(OfferNote.SHOWN, OfferNote.ACCEPTED), notes)
        assertEquals(InputIntent.Command(phrase), inputs.single().intent)
    }

    @Test
    fun theOfferToAskSwitchReachesTheRules() = runTest {
        val listening = listeningWithSession()

        storedOptions.value = ListeningOptions(offerToAsk = false)
        runCurrent()

        assertFalse(listening.state.value.offerToAsk)
    }
```

Add the imports `dev.kestrel.app.orchestrator.OfferBar` and `dev.kestrel.app.orchestrator.OfferNote` to `ListeningTest.kt` in their sorted places (`InstalledApps`, `WorkProfile`, `CommandResult`, `Outcome`, `InputIntent` and `OwnerInput` are imported already; add any that the compiler names as missing).

- [ ] **Step 2: Run them, and see them fail**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest --tests 'dev.kestrel.app.orchestrator.*' --tests dev.kestrel.app.listen.ListeningTest; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference` for `Offer`, `OfferNote`, `OfferBar`, `OfferAnswers`, `OfferCards`, `Work.OFFERING`, `AnswerWords`, `EventReading`'s `now` and the new events, effects and state fields.

- [ ] **Step 3: Write `OfferRules` and `OfferAnswers`**

Create `app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferRules.kt`:

```kotlin
package dev.kestrel.app.orchestrator

import dev.kestrel.commands.TaskPhrase

/**
 * A standing "Ask Kestrel?" offer (design spec, section 22.7.2): its [number], which its card, its timer and the answers
 * name; the [phrase] that the agent would get; and its [deadline], the moment on [EventReading.now]'s clock at which it
 * times out, [OfferRules.MILLIS] after it showed. The deadline is the one time that both the timer and the bar's seconds
 * read, and nothing moves it. Its text form shows no words.
 */
data class Offer(val number: Int, val phrase: TaskPhrase, val deadline: Long) {
    override fun toString() = "Offer($number, ${phrase.kind}, ${phrase.text.length} characters, deadline=$deadline)"
}

/** That an offer showed, or how it ended, as the activity log counts it, without words (section 22.7.4). */
enum class OfferNote(val text: String) {
    SHOWN("Ask Kestrel offer: shown"),
    ACCEPTED("Ask Kestrel offer: accepted"),
    DISMISSED("Ask Kestrel offer: dismissed"),
    ENDED("Ask Kestrel offer: ended"),
    TIMED_OUT("Ask Kestrel offer: timed out"),
}

/**
 * What the feedback bar says while an offer stands (section 22.7.2): the offer itself ([ASK]); the name that an unnamed
 * "yes" lacked ([NEEDS_NAME]); or that only the card's button counts while another app's audio plays ([BUTTON_ONLY]).
 */
enum class OfferBar { ASK, NEEDS_NAME, BUTTON_ONLY }

/** Why no offer may stand: section 22.7.2's exclusions, in the order in which [OfferRules.exclusion] reads them. */
enum class OfferExclusion {
    SWITCHED_OFF,
    CALL,
    NOT_LISTENING,
    SCREEN_OFF,
    MICROPHONE_BLOCKED,
    GOAL_OPEN,
    BUSY,
    PAUSE,
    SENSITIVE_FIELD,
    DICTATING,
    TYPING,
    AGENT_FREE,
}

/**
 * The "Ask Kestrel?" offer's own rules (design spec, sections 22.7.2 and 22.7.3), which [Rules] calls: the exclusions,
 * read from the state that the rules hold and from what has the focus; the offer's show, its words on the bar, and its
 * end with its note and, unless the owner accepted it or Kestrel is off, the 10 s pause. The answers to it are read in
 * [Rules], because they route the utterances that are no answer as every other utterance.
 */
internal object OfferRules {
    /** How long an offer stands from the moment that it shows, as a fixed constant (section 22.7.2). */
    const val MILLIS = 8_000L

    /** How long an offer that ended without an acceptance holds the next one back (section 22.7.2). */
    const val PAUSE_MILLIS = 10_000L

    /** The whole seconds that the bar shows for [millisLeft] to the deadline: a part of a second counts as a second. */
    fun secondsLeft(millisLeft: Long): Int = ((millisLeft + 999) / 1_000).toInt()

    /**
     * The first exclusion that holds in [state] with [focus], or null when an offer may stand. A standing offer
     * ([Work.OFFERING]) is no work that excludes itself.
     */
    fun exclusion(state: State, focus: InputFocus): OfferExclusion? = when {
        !state.offerToAsk -> OfferExclusion.SWITCHED_OFF
        state.inCall -> OfferExclusion.CALL
        state.mode != Mode.LISTENING -> OfferExclusion.NOT_LISTENING
        !state.screenOn -> OfferExclusion.SCREEN_OFF
        state.micBusy -> OfferExclusion.MICROPHONE_BLOCKED
        state.goal != null -> OfferExclusion.GOAL_OPEN
        (state.work != Work.IDLE && state.work != Work.OFFERING) || state.asking || state.openQuestion != null ||
            state.conversation.ownRequest -> OfferExclusion.BUSY
        state.offerPause != null -> OfferExclusion.PAUSE
        focus.privateInput != null -> OfferExclusion.SENSITIVE_FIELD
        focus.dictating -> OfferExclusion.DICTATING
        focus.typing -> OfferExclusion.TYPING
        focus.front != null && state.agentFree.isAgentFree(focus.front) -> OfferExclusion.AGENT_FREE
        else -> null
    }

    /**
     * Shows the offer of [phrase] at [now]: its deadline is [now] + [MILLIS]; its card, its words on the bar with the whole
     * time left, its timer to the deadline and its note.
     */
    fun show(state: State, phrase: TaskPhrase, now: Long): Step {
        val offer = Offer(state.offers + 1, phrase, deadline = now + MILLIS)
        return Step(
            state.copy(work = Work.OFFERING, offers = offer.number, offer = offer),
            listOf(
                Effect.ShowOffer(offer),
                Effect.Show(Feedback.Offer(offer, MILLIS, OfferBar.ASK)),
                Effect.TimeOffer(offer.deadline),
                Effect.NoteOffer(OfferNote.SHOWN),
            ),
        )
    }

    /**
     * The standing offer stays at [now], and the bar says [bar] with the time left to the same deadline; the timer runs
     * to that deadline again. Past the deadline, the offer ends as timed out instead: nothing keeps it longer.
     */
    fun keep(state: State, bar: OfferBar, now: Long): Step {
        val offer = state.offer ?: return Step(state)
        if (now >= offer.deadline) return end(state, OfferNote.TIMED_OUT)
        return Step(state, listOf(Effect.Show(Feedback.Offer(offer, offer.deadline - now, bar)), Effect.TimeOffer(offer.deadline)))
    }

    /**
     * An utterance started while the offer stands ([Event.Speaking]): its timer waits until the deadline, or, when the
     * deadline comes first, until the answer has had its time to finish (section 22.7.2). The deadline stays.
     */
    fun answering(state: State): Step {
        val offer = state.offer ?: return Step(state)
        return Step(state, listOf(Effect.TimeOffer(offer.deadline, answering = true)))
    }

    /**
     * The utterance that started ended without words ([Event.NothingHeard]) at [now]: the timer runs to the deadline again,
     * or the offer ends as timed out when the deadline has passed.
     */
    fun rearm(state: State, now: Long): Step {
        val offer = state.offer ?: return Step(state)
        if (now >= offer.deadline) return end(state, OfferNote.TIMED_OUT)
        return Step(state, listOf(Effect.TimeOffer(offer.deadline)))
    }

    /**
     * Ends the standing offer with [note]: its card and its words go, and Kestrel forgets the words. Every end but an
     * acceptance holds the next offer back for 10 s, while Kestrel is on.
     */
    fun end(state: State, note: OfferNote): Step {
        val offer = state.offer ?: return Step(state)
        val paused = note != OfferNote.ACCEPTED && state.mode != Mode.OFF
        return Step(
            state.copy(
                offer = null,
                work = if (state.work == Work.OFFERING) Work.IDLE else state.work,
                offerPause = if (paused) offer.number else state.offerPause,
            ),
            listOfNotNull(Effect.EndOffer(offer.number), Effect.NoteOffer(note), Effect.TimeOfferPause.takeIf { paused }),
        )
    }

    /**
     * After every step (section 22.7.2): a standing offer whose activity another took, or for which an exclusion became
     * true, ends at once, and the bar and the card drop its words.
     */
    fun endIfExcluded(step: Step, focus: () -> InputFocus): Step {
        val state = step.state
        if (state.offer == null) return step
        if (state.work == Work.OFFERING && exclusion(state, focus()) == null) return step
        val ended = end(state, OfferNote.ENDED)
        return Step(ended.state, step.effects + ended.effects)
    }
}
```

Create `app/src/main/kotlin/dev/kestrel/app/orchestrator/AnswerWords.kt`, the reading that the conversation's spoken
answers and the offer's answers share:

```kotlin
package dev.kestrel.app.orchestrator

import dev.kestrel.commands.text.Normalizer

/**
 * The words of a spoken answer as the answers' readers compare them (design D2 of sub-project 5; design spec, section
 * 22.7.2): Normalizer's words without the polite words and without the name, so that "Confirm." counts like "confirm",
 * "Kestrel, yes please" like "yes" and "Yes, Kestrel." like "yes". Whether the name started the utterance, which only an
 * acceptance of the offer needs, is the caller's to say.
 */
internal object AnswerWords {
    private val FILLERS = setOf("please", "now", "ok", "okay", "thanks", "thank", "you", "oh", "well")

    /** The words of [text] that count for an answer; [named] says whether Kestrel heard the name, as [Requests.read] takes it. */
    fun phrase(text: String, named: Boolean): String =
        Normalizer.words(text).filter { it !in FILLERS && Requests.read(it, named) != Request.Name }.joinToString(" ")
}
```

In `app/src/main/kotlin/dev/kestrel/app/orchestrator/VoiceAnswers.kt`, delete the line
`    private val FILLERS = setOf("please", "now", "ok", "okay", "thanks", "thank", "you", "oh", "well")`, delete the private
function `phrase` with the blank line after it, replace `    private fun yesOrNo(text: String, named: Boolean, yes: Set<String>): ChannelAnswer? = when (phrase(text, named)) {`
with `    private fun yesOrNo(text: String, named: Boolean, yes: Set<String>): ChannelAnswer? = when (AnswerWords.phrase(text, named)) {`,
and delete the import `dev.kestrel.commands.text.Normalizer`, which it no longer uses. Its behaviour stays as it is, and
`VoiceAnswersTest` checks that.

Create `app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferAnswers.kt`:

```kotlin
package dev.kestrel.app.orchestrator

/** What a transcript says to a standing "Ask Kestrel?" offer (design spec, section 22.7.2). */
internal enum class OfferAnswer {
    /** "Kestrel, yes" or "Kestrel, ask", which accepts it. */
    ACCEPT,

    /** An unnamed "yes", "ask", "do it" or "go ahead", which never accepts it: the offer stays and asks for the name. */
    NEEDS_NAME,

    /** "No", "dismiss", "cancel" or "stop", with or without the name. */
    DISMISS,
}

/**
 * Reads the answers to the "Ask Kestrel?" offer (design spec, section 22.7.2) on [AnswerWords], as [VoiceAnswers] reads
 * the conversation's. Only the name that starts the utterance accepts (section 8.3), which [Requests] decided already: a
 * [Request.Task] holds the words after it. A name elsewhere, as in "Yes, Kestrel.", is no name, and "Kestrel" alone is no
 * answer: it waits for a command, and the "yes" after it is that command. Anything else is no answer, and the offer ends
 * for it.
 */
internal object OfferAnswers {
    private val ACCEPT = setOf("yes", "ask")
    private val UNNAMED_YES = setOf("yes", "ask", "do it", "go ahead")
    private val DISMISS = setOf("no", "dismiss", "cancel", "stop")

    /**
     * The answer in the transcript [text], which Requests read as [request] after Kestrel heard the name or not
     * ([named]), or null for none.
     */
    fun read(text: String, named: Boolean, request: Request): OfferAnswer? {
        if (request is Request.Stop) return OfferAnswer.DISMISS
        val accepting = request is Request.Task
        val said = AnswerWords.phrase(if (request is Request.Task) request.text else text, named)
        return when {
            said in DISMISS -> OfferAnswer.DISMISS
            accepting && said in ACCEPT -> OfferAnswer.ACCEPT
            !accepting && said in UNNAMED_YES -> OfferAnswer.NEEDS_NAME
            else -> null
        }
    }
}
```

`AgentFreeApps` becomes a value that the state holds and compares: in
`core/safety/src/main/kotlin/dev/kestrel/safety/AgentFreeApps.kt`, replace `class AgentFreeApps(` with
`data class AgentFreeApps(`. Its `isAgentFree`, which already counts Kestrel's own app, stays the one reading of the
list, so that the offer's exclusion and every other caller read it alike.

- [ ] **Step 4: The offer's state, events, feedback and effects in `Rules.kt`**

In `Rules.kt`, add the imports `dev.kestrel.commands.TaskPhrase` and `dev.kestrel.safety.AgentFreeApps` in their sorted places.

In `enum class Work`, after:

```kotlin
    /** An instant command runs (section 7.3): it may ask a question or count down, and "stop" or "cancel" cancel it. */
    RUNNING_COMMAND,
```

add:

```kotlin

    /**
     * An "Ask Kestrel?" offer stands (design spec, section 22.7.2): the next utterance answers it, and its card, its timer
     * and any exclusion that becomes true may end it.
     */
    OFFERING,
```

In the KDoc of `State`, replace:

```kotlin
 * apps that "open X" chooses from, as Listening read them last ([Event.Apps]), or null before the first read: the routing
 * of section 9.5 reads them ([InstantRouting]).
 */
```

with:

```kotlin
 * apps that "open X" chooses from, as Listening read them last ([Event.Apps]), or null before the first read: the routing
 * of section 9.5 reads them ([InstantRouting]). The "Ask Kestrel?" offer (section 22.7.2): [offerToAsk] is the switch of
 * the page "Listening and activation"; [agentFree] is the list of agent-free apps as the settings hold it, whose
 * [AgentFreeApps.isAgentFree] counts Kestrel's own app too; [otherAudio]: another app plays media or game audio, so that only the card's button accepts an offer;
 * [offers] numbers the offers; [offer] is the one that stands, while [work] is [Work.OFFERING]; [candidate] is the task
 * phrase whose bare speech runs now and may end in an offer; [offerPause] is the offer whose end without an acceptance
 * holds the next one back for 10 s.
 */
```

after the field `    val apps: InstalledApps<InstalledApp>? = null,` add:

```kotlin
    val offerToAsk: Boolean = true,
    val agentFree: AgentFreeApps = AgentFreeApps(),
    val otherAudio: Boolean = false,
    val offers: Int = 0,
    val offer: Offer? = null,
    val candidate: TaskPhrase? = null,
    val offerPause: Int? = null,
```

and in `State.toString`, replace `            "apps=$apps)"` with:

```kotlin
            "apps=$apps, offerToAsk=$offerToAsk, agentFree=$agentFree, otherAudio=$otherAudio, offers=$offers, " +
            "offer=$offer, candidate=$candidate, offerPause=$offerPause)"
```

In `sealed interface Event`, replace:

```kotlin
    /** The owner's choices for listening, as Listening read them at its start or after a change (section 15). */
    data class Options(val onWakeUp: WakeUpMode, val pauseAfterSilence: Boolean, val callCommands: Boolean) : Event
```

with:

```kotlin
    /**
     * The owner's choices for listening, as Listening read them at its start or after a change (section 15), with the
     * switch "Offer to ask Kestrel" ([offerToAsk], section 22.7.2).
     */
    data class Options(val onWakeUp: WakeUpMode, val pauseAfterSilence: Boolean, val callCommands: Boolean, val offerToAsk: Boolean = true) : Event
```

and after:

```kotlin
    data class Apps(val installed: InstalledApps<InstalledApp>) : Event
```

add:

```kotlin

    /** Offer number [offer] has stood for its 8 s (section 22.7.2). */
    data class OfferTimedOut(val offer: Int) : Event

    /** The owner tapped Ask ([ask]) or Dismiss on offer number [offer]'s card (section 22.7.2). */
    data class OfferAnswered(val offer: Int, val ask: Boolean) : Event

    /** The owner touched the screen outside offer number [offer]'s card (sections 14.1 and 22.7.2). */
    data class OfferTouched(val offer: Int) : Event

    /** The 10 s after offer number [offer] ended without an acceptance have passed (section 22.7.2). */
    data class OfferPauseEnded(val offer: Int) : Event

    /**
     * The screen layer built a snapshot after a settled change of the screen (section 9.2): what has the focus, or the app
     * in front, may have changed. AppGraph sends it only while an offer stands, whose exclusions the rules then read again.
     */
    data object ScreenSettled : Event

    /** Another app's audio of a media or game usage started ([playing]) or stopped (section 22.7.2). */
    data class OtherAudio(val playing: Boolean) : Event

    /** The list of agent-free apps as the settings hold it (sections 12.5 and 22.7.2); its text form names no app. */
    data class AgentFree(val apps: AgentFreeApps) : Event
```

In `sealed interface Feedback`, after:

```kotlin
    data class FollowUp(val seconds: Int, val reply: Int) : Feedback
```

add:

```kotlin

    /**
     * The "Ask Kestrel?" offer [offer] with [millisLeft] to its deadline, which the bar counts down from, saying [bar]
     * (section 22.7.2). The rules compute [millisLeft] from the one deadline, so that the bar and the timer agree.
     */
    data class Offer(val offer: dev.kestrel.app.orchestrator.Offer, val millisLeft: Long, val bar: OfferBar) : Feedback {
        override fun toString() = "Offer(${offer.number}, $millisLeft, $bar)"
    }
```

In `sealed interface Effect`, after the effect `TimeFollowUp` (the line `    data class TimeFollowUp(val answering: Boolean = false) : Effect`) add:

```kotlin

    /**
     * Shows [offer]'s card with Ask and Dismiss, which a touch outside it also ends (section 22.7.2). Its answers come back
     * as [Event.OfferAnswered] and [Event.OfferTouched].
     */
    data class ShowOffer(val offer: Offer) : Effect {
        override fun toString() = "ShowOffer(${offer.number})"
    }

    /** Offer number [offer] ended: its card goes, and its words leave the bar. */
    data class EndOffer(val offer: Int) : Effect

    /** Writes [note] to the activity log, without words (section 22.7.4). */
    data class NoteOffer(val note: OfferNote) : Effect

    /**
     * Starts the timer that ends the standing offer ([Event.OfferTimedOut]), in place of the one that runs: until
     * [deadline] on [EventReading.now]'s clock, or, with [answering], once the owner has started an utterance before it,
     * until the later of [deadline] and the time to finish and transcribe that utterance. The Orchestrator runs it itself.
     */
    data class TimeOffer(val deadline: Long, val answering: Boolean = false) : Effect

    /** Starts the timer of the 10 s pause after an offer's end ([Event.OfferPauseEnded]). The Orchestrator runs it itself. */
    data object TimeOfferPause : Effect
```

- [ ] **Step 5: The offer's rules in `Rules.kt`**

Replace the body of `next`:

```kotlin
            switchVoices(state, silenceTimer(state, event, endLateAnswers(endFollowUp(state, withoutFollowUp(state, react(state, event, reading)))))),
```

with:

```kotlin
            switchVoices(
                state,
                silenceTimer(state, event, endLateAnswers(endFollowUp(state, withoutFollowUp(state, OfferRules.endIfExcluded(react(state, event, reading), reading.focus))))),
            ),
```

In `withoutCommand`, in the branch `Event.Speaking -> when {`, after the line `            state.work == Work.FOLLOWING_UP -> Step(state, listOf(Effect.TimeFollowUp(answering = true)))` add:

```kotlin
            // Section 22.7.2: an answer that the owner started before the offer's deadline may finish; the deadline stays.
            state.work == Work.OFFERING -> OfferRules.answering(state)
```

in the branch `Event.NothingHeard -> when {`, after the line `            state.work == Work.FOLLOWING_UP -> Step(state.copy(work = Work.IDLE))` add:

```kotlin
            state.work == Work.OFFERING -> OfferRules.rearm(state, reading.now())
```

replace:

```kotlin
        is Event.Options -> Step(
            state.copy(onWakeUp = event.onWakeUp, pauseAfterSilence = event.pauseAfterSilence, callCommands = event.callCommands),
        )
```

with:

```kotlin
        is Event.Options -> Step(
            state.copy(
                onWakeUp = event.onWakeUp,
                pauseAfterSilence = event.pauseAfterSilence,
                callCommands = event.callCommands,
                offerToAsk = event.offerToAsk,
            ),
        )
```

and after `        is Event.Apps -> Step(state.copy(apps = event.installed))` add:

```kotlin
        is Event.AgentFree -> Step(state.copy(agentFree = event.apps))
        is Event.OtherAudio -> Step(state.copy(otherAudio = event.playing))
        // OfferRules.endIfExcluded reads the focus again after this step.
        Event.ScreenSettled -> Step(state)
        is Event.OfferTimedOut -> if (state.offer?.number == event.offer) OfferRules.end(state, OfferNote.TIMED_OUT) else Step(state)
        is Event.OfferTouched -> if (state.offer?.number == event.offer) OfferRules.end(state, OfferNote.ENDED) else Step(state)
        is Event.OfferAnswered -> when {
            state.offer?.number != event.offer -> Step(state)
            event.ask -> accept(state, reading, heard = null)
            else -> OfferRules.end(state, OfferNote.DISMISSED)
        }
        is Event.OfferPauseEnded -> if (state.offerPause == event.offer) Step(state.copy(offerPause = null)) else Step(state)
```

In `heard`, replace:

```kotlin
            Work.IDLE -> idle(counted, request, event, reading, shown, event.spokeAt)
```

with:

```kotlin
            Work.IDLE -> idle(counted, request, event, reading, shown, event.spokeAt)
            Work.OFFERING -> whileOffering(counted, request, event, reading, shown)
```

After the function `whileAwaitingTask` add:

```kotlin
    // Section 22.7.2: a transcript while the "Ask Kestrel?" offer stands. "Kestrel, yes" or "Kestrel, ask" accepts it after
    // the third check, unless another app's audio plays, when only the card's button does; an unnamed "yes" leaves it and
    // asks for the name; "no", "dismiss", "cancel" or "stop" end it; any other utterance ends it and is routed as it would
    // be without it.
    private fun whileOffering(state: State, request: Request, event: Event.Heard, reading: EventReading, shown: Effect): Step =
        when (OfferAnswers.read(event.text, event.named, request)) {
            OfferAnswer.ACCEPT ->
                if (state.otherAudio) OfferRules.keep(state, OfferBar.BUTTON_ONLY, reading.now()) else accept(state, reading, event, shown)
            OfferAnswer.NEEDS_NAME -> OfferRules.keep(state, OfferBar.NEEDS_NAME, reading.now())
            OfferAnswer.DISMISS -> OfferRules.end(state, OfferNote.DISMISSED).let { Step(it.state, listOf(shown) + it.effects) }
            null -> OfferRules.end(state, OfferNote.ENDED).then { idle(it, request, event, reading, shown, event.spokeAt) }
        }

    // Section 22.7.2: the owner accepted the offer with his name or the card's Ask. After the third check of the
    // exclusions, the phrase goes to the conversation as a spoken command, exactly as if he had said "Kestrel" before it:
    // its record's request is the phrase as the card showed it. [heard] is the acceptance's transcript, or null for the
    // card.
    private fun accept(state: State, reading: EventReading, heard: Event.Heard?, vararg first: Effect): Step {
        val offer = state.offer ?: return Step(state)
        if (OfferRules.exclusion(state, reading.focus()) != null) return OfferRules.end(state, OfferNote.ENDED)
        return OfferRules.end(state, OfferNote.ACCEPTED).then { converse(it, InputIntent.Command(offer.phrase.text), heard, *first) }
    }
```

Replace the function `startCommand`'s first two lines:

```kotlin
    private fun startCommand(state: State, text: String, reading: EventReading, shown: Effect, spokeAt: Long?): Step {
        val parsed = InstantRouting.route(text, state.apps, reading.dictates(text))?.command ?: return Step(state, listOf(shown))
        if (parsed != Command.Again) return runCommand(state, parsed, text, spokeAt, shown)
```

with:

```kotlin
    private fun startCommand(state: State, text: String, reading: EventReading, shown: Effect, spokeAt: Long?): Step {
        val route = InstantRouting.route(text, state.apps, reading.dictates(text)) ?: return Step(state, listOf(shown))
        val parsed = route.command
        if (parsed != Command.Again) {
            // Section 22.7.2: a task phrase runs as the bare speech that it is. When no exclusion holds as it is routed, the
            // first of the offer's three checks, its run may end in an offer.
            val candidate = (route as? TaskPhrase)?.takeIf { OfferRules.exclusion(state, reading.focus()) == null }
            return runCommand(state.copy(candidate = candidate), parsed, text, spokeAt, shown)
        }
```

and the comment above it:

```kotlin
    // Section 9.5: the routing reads the transcript, so that an "open" phrase that names no installed app is bare speech,
    // decided before any command runs or Kestrel says anything.
```

with:

```kotlin
    // Section 9.5: the routing reads the transcript, so that an "open" phrase that names no installed app is bare speech,
    // decided before any command runs or Kestrel says anything; such a phrase that is clearly a task is a task phrase
    // (section 22.7.2).
```

In `commandEnded`, replace:

```kotlin
            lastCommand = if (repeat) result.acted ?: state.running else state.lastCommand,
            lastHeard = if (repeat) state.heard else state.lastHeard,
        )
```

with:

```kotlin
            lastCommand = if (repeat) result.acted ?: state.running else state.lastCommand,
            lastHeard = if (repeat) state.heard else state.lastHeard,
            candidate = null,
        )
```

and replace:

```kotlin
        if (said != null) step = step.then { say(it, Reply.Text(said)) }
        if (passOn == null) return step
        return step.then { heard(it, Event.Heard(passOn, named = false), reading) }
```

with:

```kotlin
        if (said != null) step = step.then { say(it, Reply.Text(said)) }
        // Section 22.7.2: a task phrase whose bare speech acted on nothing, and said and showed nothing, gets the offer,
        // when no exclusion holds right before it shows, the second of the three checks.
        val phrase = state.candidate
        if (phrase != null && result.outcome == Outcome.IGNORED && show == null && said == null && passOn == null &&
            OfferRules.exclusion(ended, reading.focus()) == null
        ) {
            return step.then { OfferRules.show(it, phrase, reading.now()) }
        }
        if (passOn == null) return step
        return step.then { heard(it, Event.Heard(passOn, named = false), reading) }
```

In `duringCommand`'s branch `is Event.ScreenHeld`, replace `            Step(state.copy(work = Work.IDLE, running = null, heard = null, asking = false, counting = false), listOf(Effect.Show(Feedback.GoalBusy)))` with `            Step(state.copy(work = Work.IDLE, running = null, heard = null, asking = false, counting = false, candidate = null), listOf(Effect.Show(Feedback.GoalBusy)))`; in `leaveCommand`, replace `        state.copy(work = Work.IDLE, running = null, heard = null, asking = false, counting = false),` with `        state.copy(work = Work.IDLE, running = null, heard = null, asking = false, counting = false, candidate = null),`.

In `turnOff`, after the line `            finalReply = null,` add:

```kotlin
            // The pause against a TV's flicker of offers is moot once Kestrel is off; OfferRules ends a standing offer.
            offerPause = null,
            candidate = null,
```

- [ ] **Step 6: One clock for the offer's deadline, and the Orchestrator runs the offer's two timers**

The offer has one deadline, the moment that it showed plus `OfferRules.MILLIS` (section 22.7.2). The rules set it and
compute the bar's time left from it, and the Orchestrator's timer waits for it, so all three read the same clock: the
`now` of `EventReading`. In `app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt`, replace the KDoc and the
class `EventReading`:

```kotlin
/**
 * What the Rules read as the Orchestrator handles an event, without a binder call and without keeping a copy of the
 * executor's state (design spec, sections 9.5 and 22.7.2): whether dictation would type the words that it gets into the
 * focused field ([dictates], the routing's rule of section 9.5), and what has the focus ([focus]), both from the newest
 * snapshot. Each is read only where a rule needs it.
 */
class EventReading(
    val dictates: (String) -> Boolean = { false },
    val focus: () -> InputFocus = { InputFocus.NONE },
) {
```

with:

```kotlin
/**
 * What the Rules read as the Orchestrator handles an event, without a binder call and without keeping a copy of the
 * executor's state (design spec, sections 9.5 and 22.7.2): whether dictation would type the words that it gets into the
 * focused field ([dictates], the routing's rule of section 9.5), and what has the focus ([focus]), both from the newest
 * snapshot; and the time in milliseconds on a monotonic clock ([now]), which the offer's deadline and its timer share.
 * Each is read only where a rule needs it.
 */
class EventReading(
    val dictates: (String) -> Boolean = { false },
    val focus: () -> InputFocus = { InputFocus.NONE },
    val now: () -> Long = { 0L },
) {
```

In `Orchestrator.kt`, add to the class KDoc, after `an utterance in it (design 6.6 of sub-project 7).`, the sentence ` An "Ask Kestrel?" offer's timer runs to the offer's one deadline on [EventReading.now]'s clock, or, once the owner has started an utterance before it, to the later of that deadline and [answerMillis] from the start, and the pause after its end lasts [offerPauseMillis] (section 22.7.2).`; after the parameter `    private val lateMillis: Long = LATE_MILLIS,` add:

```kotlin
    private val offerPauseMillis: Long = OfferRules.PAUSE_MILLIS,
```

after `    private var followUp: Job? = null` add:

```kotlin
    private var offer: Job? = null
    private var offerPause: Job? = null
```

after:

```kotlin
        if (step.state.work != Work.FOLLOWING_UP) {
            followUp?.cancel()
            followUp = null
        }
```

add:

```kotlin
        if (step.state.work != Work.OFFERING) {
            offer?.cancel()
            offer = null
        }
        if (step.state.offerPause == null) {
            offerPause?.cancel()
            offerPause = null
        }
```

and replace:

```kotlin
            } else if (effect == Effect.TimeSilence) {
```

with:

```kotlin
            } else if (effect is Effect.TimeOffer) {
                val number = step.state.offer?.number
                if (number != null) {
                    val left = effect.deadline - reading.now()
                    val millis = if (effect.answering) maxOf(left, answerMillis) else maxOf(left, 0L)
                    offer?.cancel()
                    offer = scope.launch {
                        delay(millis)
                        send(Event.OfferTimedOut(number))
                    }
                }
            } else if (effect == Effect.TimeOfferPause) {
                val number = step.state.offerPause
                if (number != null) {
                    offerPause?.cancel()
                    offerPause = scope.launch {
                        delay(offerPauseMillis)
                        send(Event.OfferPauseEnded(number))
                    }
                }
            } else if (effect == Effect.TimeSilence) {
```

- [ ] **Step 7: The port of the card, the switch and the bar's owner**

Create `app/src/main/kotlin/dev/kestrel/app/listen/OfferCards.kt`:

```kotlin
package dev.kestrel.app.listen

/**
 * The "Ask Kestrel?" offer's card (design spec, section 22.7.2), which Listening shows for the Orchestrator's
 * `Effect.ShowOffer` and ends for its `Effect.EndOffer`. Its answers, Ask, Dismiss and a touch outside it, come back to the
 * Orchestrator as events that name the offer. Listening calls it on its controller's thread, so it must return quickly.
 */
internal interface OfferCards {
    /** Shows offer number [offer]'s card with [phrase] until it is answered or [end]ed. */
    fun show(offer: Int, phrase: String)

    /** Ends offer number [offer]'s card, if it still shows. */
    fun end(offer: Int)

    companion object {
        /** No card, for a Listening without a screen session's cards, as in the JVM tests. */
        val NONE: OfferCards = object : OfferCards {
            override fun show(offer: Int, phrase: String) = Unit

            override fun end(offer: Int) = Unit
        }
    }
}
```

In `ListeningOptions.kt`, replace:

```kotlin
 * with a connected Bluetooth headset's microphone. A fresh install, and a value that this version cannot read, give the
 * defaults.
 */
```

with:

```kotlin
 * with a connected Bluetooth headset's microphone. [offerToAsk]: an unnamed "open" phrase that is clearly a task gets the
 * "Ask Kestrel?" offer (section 22.7.2). A fresh install, a value that this version cannot read, and a value stored before
 * a choice existed give the defaults.
 */
```

and replace `    val earbudMicrophone: Boolean = false,` with:

```kotlin
    val earbudMicrophone: Boolean = false,
    val offerToAsk: Boolean = true,
```

In `OwnedBar.kt`, after:

```kotlin
    /** The follow-up window's countdown, "Go on…" with the seconds left. */
    data object FollowUp : BarOwner
```

add:

```kotlin

    /** The "Ask Kestrel?" offer number [offer] with its seconds left (section 22.7.2). */
    data class Offer(val offer: Int) : BarOwner
```

- [ ] **Step 8: Listening performs the offer's effects and counts its seconds down**

In `Listening.kt`, add the imports `dev.kestrel.app.orchestrator.OfferBar`, `dev.kestrel.app.orchestrator.OfferNote` and `dev.kestrel.app.orchestrator.OfferRules` in their sorted places.

In `ListeningTexts`, after `    fun goOn(seconds: Int): String = "Go on… $seconds"` add:

```kotlin

    /** The "Ask Kestrel?" offer's bar with the whole seconds left to its deadline (section 22.7.2). */
    fun offer(bar: OfferBar, phrase: String, seconds: Int): String = when (bar) {
        OfferBar.ASK -> "Ask Kestrel: \"$phrase\"? Tap Ask or say 'Kestrel, yes'. $seconds"
        OfferBar.NEEDS_NAME -> "Say 'Kestrel, yes' or tap Ask. $seconds"
        OfferBar.BUTTON_ONLY -> "Another app plays audio, so tap Ask. $seconds"
    }
```

Add to `Listening`'s class KDoc, after the sentence that ends `failed, after a session that opened once Kestrel was off, and after the close of a session at Off.`, the sentence: ` The "Ask Kestrel?" offer (section 22.7.2) shows its card through [offers] and counts its seconds down on the bar from the time left to its deadline, which the rules compute on [uptime]'s clock; the bar shows no heard words while privateInput is true, and [noteOffer] writes each offer's notes to the activity log, without words.` Add the import `android.os.SystemClock` in its sorted place, and replace the constructor's last parameter:

```kotlin
    private val enginesClosed: suspend () -> Unit = {},
) {
```

with:

```kotlin
    private val enginesClosed: suspend () -> Unit = {},
    private val offers: OfferCards = OfferCards.NONE,
    private val noteOffer: (OfferNote) -> Unit = {},
    private val uptime: () -> Long = SystemClock::uptimeMillis,
) {
```

replace `        reading = EventReading(::dictates, ::focus),` (Task 3's line in the Orchestrator's construction) with `        reading = EventReading(::dictates, ::focus, uptime),`,

replace `                    send(Event.Options(chosen.onWakeUp, chosen.pauseAfterSilence, chosen.callCommands))` with `                    send(Event.Options(chosen.onWakeUp, chosen.pauseAfterSilence, chosen.callCommands, chosen.offerToAsk))`, and after `    private var followUpTicker: Job? = null` add:

```kotlin

    // Only [thread] uses these: the standing offer's words on the bar and their countdown (section 22.7.2).
    private var offerShown: Feedback.Offer? = null
    private var offerTicker: Job? = null
```

In `performUnguarded`, after:

```kotlin
                (effect.feedback as? Feedback.FollowUp)?.let {
                    countDown(it)
                    return
                }
```

add:

```kotlin
                (effect.feedback as? Feedback.Offer)?.let {
                    countDownOffer(it)
                    return
                }
```

replace `            is Effect.WaitForTask, Effect.TimeSilence, is Effect.WaitForAnswer, Effect.TimeLateAnswers, is Effect.TimeFollowUp -> Unit` with:

```kotlin
            is Effect.WaitForTask, Effect.TimeSilence, is Effect.WaitForAnswer, Effect.TimeLateAnswers, is Effect.TimeFollowUp,
            is Effect.TimeOffer, Effect.TimeOfferPause,
            -> Unit
```

and after `            is Effect.CallCommand -> carryOut(effect.command)` add:

```kotlin
            // Section 22.7.2: the offer's card, never while privateInput is true (section 13.5); its answers come back as
            // events.
            is Effect.ShowOffer -> if (privateInput() == null) offers.show(effect.offer.number, effect.offer.phrase.text)
            is Effect.EndOffer -> {
                offers.end(effect.offer)
                endOfferCountDown(effect.offer)
            }
            is Effect.NoteOffer -> noteOffer(effect.note)
```

In `text(feedback)`, after `        is Feedback.FollowUp -> ListeningTexts.goOn(feedback.seconds)` add `        is Feedback.Offer -> ListeningTexts.offer(feedback.bar, feedback.offer.phrase.text, OfferRules.secondsLeft(feedback.millisLeft))`; in `owner(feedback)`, after `        is Feedback.ConversationText -> feedback.finalReply?.let { BarOwner.FinalReply(it) } ?: BarOwner.Other` add `        is Feedback.Offer -> BarOwner.Offer(feedback.offer.number)`.

After the function `endCountDown` add:

```kotlin

    // Section 22.7.2: the offer with the seconds left to its one deadline, until it ends. Every text of the offer, the
    // first, the name that an unnamed "yes" lacked or the button that another app's audio leaves, carries the time left
    // that the rules computed from the deadline, and the countdown starts again from it, so that the bar never shows more
    // time than the timer has. While privateInput is true the bar shows no heard words (section 13.5): the countdown lets
    // the bar go, and the Rules end the offer. A text that someone else showed since stops it for good.
    private fun countDownOffer(shown: Feedback.Offer) {
        val owner = BarOwner.Offer(shown.offer.number)
        offerShown = shown
        offerTicker?.cancel()
        offerTicker = scope.launch(thread) {
            val first = OfferRules.secondsLeft(shown.millisLeft)
            // The part of a second that is left first, then whole seconds, so that each number shows while it is true.
            var wait = shown.millisLeft - (first - 1) * COUNT_DOWN_MILLIS
            for (left in first downTo 1) {
                if (privateInput() != null) {
                    bar.release(owner)
                    return@launch
                }
                val text = ListeningTexts.offer(shown.bar, shown.offer.phrase.text, left)
                if (left == first) bar.show(text, keep = true, owner = owner) else if (!bar.takeOver(text, owner, over = owner)) return@launch
                delay(wait)
                wait = COUNT_DOWN_MILLIS
            }
        }
    }

    // The offer ended: its countdown stops, and its words leave the bar; a text that someone else showed since stays.
    private fun endOfferCountDown(offer: Int) {
        if (offerShown?.offer?.number != offer) return
        offerShown = null
        offerTicker?.cancel()
        offerTicker = null
        bar.release(BarOwner.Offer(offer))
    }
```

- [ ] **Step 9: Run `:app`'s and `:core:safety`'s JVM tests**

Run: `scripts\gradle.ps1 :core:safety:test :app:testDebugUnitTest; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`; `:core:safety` S₀ + 2; `:app` A₀ + 4 + 24 tests, all passing, among them the 19 of `OfferRulesTest`, the 2 of `OfferAnswersTest`, `OrchestratorTest#anOfferEndsEightSecondsAfterItShowedWhateverIsHeardAndItsPauseTenSecondsLater`, `ListeningTest`'s two new tests and the unchanged `VoiceAnswersTest`, which now reads its words through `AnswerWords`. A test from before this plan that now fails is a finding: stop and report it with its name.

- [ ] **Step 10: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferRules.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/OfferAnswers.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/AnswerWords.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/VoiceAnswers.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/InputFocus.kt app/src/main/kotlin/dev/kestrel/app/listen/OfferCards.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/Rules.kt app/src/main/kotlin/dev/kestrel/app/orchestrator/Orchestrator.kt app/src/main/kotlin/dev/kestrel/app/listen/Listening.kt app/src/main/kotlin/dev/kestrel/app/listen/ListeningOptions.kt app/src/main/kotlin/dev/kestrel/app/listen/OwnedBar.kt core/safety/src/main/kotlin/dev/kestrel/safety/AgentFreeApps.kt app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferRulesTest.kt app/src/test/kotlin/dev/kestrel/app/orchestrator/OfferAnswersTest.kt app/src/test/kotlin/dev/kestrel/app/orchestrator/OrchestratorTest.kt app/src/test/kotlin/dev/kestrel/app/listen/ListeningTest.kt
git commit -m "app: the Orchestrator's rules offer to ask Kestrel for an unnamed task phrase, with every exclusion checked when routed, shown and accepted, and accept it only with the name or the card (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 5: The offer's card through `CardDesk`, with a touch elsewhere

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/conversation/OwnCardKeys.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/CardOffers.kt`
- Modify: `core/screen/src/main/kotlin/dev/kestrel/screen/overlay/CardQuestion.kt`, `core/screen/src/main/kotlin/dev/kestrel/screen/overlay/QuestionCard.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/OwnerCard.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/OwnerSupport.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/TextChannel.kt`, `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`, `app/src/main/res/values/strings_card.xml`
- Test: `app/src/test/kotlin/dev/kestrel/app/conversation/CardOffersTest.kt` (new), `app/src/test/kotlin/dev/kestrel/app/conversation/OwnerCardTest.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/CardDeskTest.kt`

**Interfaces:**
- Consumes: `OfferCards`, `OfferNote`, `Event.OfferAnswered`, `Event.OfferTouched`, `Listening(…, offers, noteOffer)` (Task 4).
- Produces: `CardQuestion.outsideTouch`; `CardEnd.TouchedOutside`; `CardChoice.Ask`, `Dismiss`, `Elsewhere`; `OwnerCard.endsOnTouchElsewhere` and `OwnerCard.offer(key, phrase)`; `OwnCardKeys.next()`; `CardOffers`. Task 9's device tests press the card through `CardPresser` with `CardChoice.Ask` and `Dismiss`.

Counts: `:app` JVM A₀ + 32 (OwnerCardTest + 1, CardDeskTest + 1, CardOffersTest 2).

- [ ] **Step 1: Write the failing tests**

In `OwnerCardTest.kt`, add this test at the end of the class body:

```kotlin
    // Design spec, section 22.7.2: the offer's card says the phrase, has Dismiss and Ask, and a touch elsewhere ends it.
    @Test
    fun theOffersCardHasDismissAndAskAndEndsOnATouchElsewhere() {
        val card = OwnerCard.offer(-3, "Open the email from Ana")

        assertEquals("Ask Kestrel: \"Open the email from Ana\"?", card.text)
        assertEquals(listOf(CardChoice.Dismiss, CardChoice.Ask), card.choices)
        assertTrue(card.takes(CardChoice.Elsewhere))
        assertEquals(ChannelAnswer.Yes, CardChoice.Ask.answer)
        assertEquals(ChannelAnswer.No, CardChoice.Dismiss.answer)
        assertNull(CardChoice.Elsewhere.answer)
        assertFalse(OwnerCard.handOver(-4, "Unlock it.").takes(CardChoice.Elsewhere))
        assertFalse(card.answersOnScreen)
        assertFalse("Ana" in card.toString())
    }
```

In `CardDeskTest.kt`, add this test after `twoChannelsOfOneQuestionShareOneCardWithTheMostChoicesAndBothGetTheTap`:

```kotlin
    // Design spec, section 22.7.2: a touch outside the card answers a card that ends on it, on the path of every tap, and
    // no other card.
    @Test
    fun aTouchElsewhereAnswersACardThatEndsOnItAndNoOther() = runTest {
        val desk = desk()
        val offer = async { desk.ask(OwnerCard.offer(-1, "Open the email from Ana")) }
        runCurrent()
        overlay.tap(CardChoice.Elsewhere)
        runCurrent()
        assertEquals(CardTap(CardChoice.Elsewhere, 1), offer.await())

        val voice = async { desk.ask(voiceCard) }
        runCurrent()
        overlay.tap(CardChoice.Elsewhere)
        runCurrent()
        assertFalse(voice.isCompleted)
        voice.cancel()
    }
```

Create `app/src/test/kotlin/dev/kestrel/app/conversation/CardOffersTest.kt`:

```kotlin
package dev.kestrel.app.conversation

import dev.kestrel.app.orchestrator.Event
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "Ask Kestrel?" offer's card through the card desk (design spec, sections 22.7.2 and 22.7.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class CardOffersTest {
    private val sent = mutableListOf<Event>()

    private class FakeCards : OwnerCards {
        val asked = mutableListOf<OwnerCard>()
        val answer = CompletableDeferred<CardTap>()
        var withdrawn = 0

        override suspend fun ask(card: OwnerCard, onReply: () -> Unit): CardTap {
            asked += card
            try {
                return answer.await()
            } catch (e: CancellationException) {
                withdrawn++
                throw e
            }
        }
    }

    @Test
    fun eachAnswerOfTheCardGoesToTheOrchestratorWithTheOffersNumber() = runTest {
        for ((choice, event) in listOf(
            CardChoice.Ask to Event.OfferAnswered(5, ask = true),
            CardChoice.Dismiss to Event.OfferAnswered(5, ask = false),
            CardChoice.Elsewhere to Event.OfferTouched(5),
        )) {
            val cards = FakeCards()
            val offers = CardOffers(cards, backgroundScope, keys = { -9 }) { sent += it }

            offers.show(5, "Open the email from Ana")
            runCurrent()
            assertEquals(listOf(OwnerCard.offer(-9, "Open the email from Ana")), cards.asked)
            cards.answer.complete(CardTap(choice, 1))
            runCurrent()

            assertEquals(listOf(event), sent)
            sent.clear()
        }
    }

    @Test
    fun theEndOfItsOfferWithdrawsTheCardAndAnOlderOffersEndChangesNothing() = runTest {
        val cards = FakeCards()
        val offers = CardOffers(cards, backgroundScope, keys = { -9 }) { sent += it }
        offers.show(5, "Open the email from Ana")
        runCurrent()

        offers.end(4)
        runCurrent()
        assertEquals(0, cards.withdrawn)
        offers.end(5)
        runCurrent()

        assertEquals(1, cards.withdrawn)
        assertEquals(emptyList<Event>(), sent)
    }
}
```

- [ ] **Step 2: Run them, and see them fail**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest --tests 'dev.kestrel.app.conversation.*'; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference` for `CardOffers`, `OwnerCard.offer`, `CardChoice.Ask`, `Dismiss` and `Elsewhere`.

- [ ] **Step 3: The card window reports a touch outside it**

In `CardQuestion.kt`, replace:

```kotlin
/**
 * A question on Kestrel's card (design 10.3 of sub-project 7): [key] names it, [text] is what the card says, [buttons] are
 * its buttons' labels, in order, and [pad], when it is set, puts a number keypad above them. toString prints no words.
 */
data class CardQuestion(val key: Int, val text: String, val buttons: List<String>, val pad: NumberPad? = null) {
    init {
        require(buttons.isNotEmpty()) { "A card has at least one button" }
    }

    override fun toString(): String = "CardQuestion(key=$key, text=${text.length} chars, buttons=${buttons.size}, pad=${pad != null})"
}
```

with:

```kotlin
/**
 * A question on Kestrel's card (design 10.3 of sub-project 7): [key] names it, [text] is what the card says, [buttons] are
 * its buttons' labels, in order, and [pad], when it is set, puts a number keypad above them. With [outsideTouch], a touch
 * anywhere outside the card ends it, as the "Ask Kestrel?" offer's card ends (design spec, section 22.7.2). toString
 * prints no words.
 */
data class CardQuestion(
    val key: Int,
    val text: String,
    val buttons: List<String>,
    val pad: NumberPad? = null,
    val outsideTouch: Boolean = false,
) {
    init {
        require(buttons.isNotEmpty()) { "A card has at least one button" }
    }

    override fun toString(): String =
        "CardQuestion(key=$key, text=${text.length} chars, buttons=${buttons.size}, pad=${pad != null}, outsideTouch=$outsideTouch)"
}
```

and replace:

```kotlin
    /** The owner entered [value] on the card's keypad. */
    data class Number<out S>(val value: Int, override val stamp: S) : Answered<S>
```

with:

```kotlin
    /** The owner entered [value] on the card's keypad. */
    data class Number<out S>(val value: Int, override val stamp: S) : Answered<S>

    /** The owner touched the screen outside a card whose question has [CardQuestion.outsideTouch]. */
    data class TouchedOutside<out S>(override val stamp: S) : Answered<S>
```

In `QuestionCard.kt`, add the imports `android.annotation.SuppressLint` and `android.view.MotionEvent` in their sorted places; replace:

```kotlin
        fun attach() {
            if (!host.show(view, params(atTop))) {
```

with:

```kotlin
        fun attach() {
            if (!host.show(view, params(atTop, question.outsideTouch))) {
```

replace (in `move`):

```kotlin
            atTop = !atTop
            if (!host.show(view, params(atTop))) {
```

with:

```kotlin
            atTop = !atTop
            if (!host.show(view, params(atTop, question.outsideTouch))) {
```

replace:

```kotlin
        private fun build(): LinearLayout {
            val context = host.context
            val padding = dp(16f).toInt()
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
```

with:

```kotlin
        // On purpose: the card only learns of a touch outside it, for a question that ends on one, and offers no click
        // action for it.
        @SuppressLint("ClickableViewAccessibility")
        private fun build(): LinearLayout {
            val context = host.context
            val padding = dp(16f).toInt()
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                // Design spec, section 22.7.2: a touch anywhere else ends such a card at once, also before it is armed,
                // because the arming guards only its buttons.
                if (question.outsideTouch) {
                    setOnTouchListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) end(CardEnd.TouchedOutside(stamp()))
                        false
                    }
                }
```

and replace:

```kotlin
    // At the bottom, or at the top once the keypad's Move key took the card there.
    private fun params(top: Boolean) = LayoutParams(
        host.context.resources.displayMetrics.widthPixels - 2 * dp(16f).toInt(),
        LayoutParams.WRAP_CONTENT,
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        // Touches outside the card go to the app below; Kestrel's touch watcher reports them (section 14.1).
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
```

with:

```kotlin
    // At the bottom, or at the top once the keypad's Move key took the card there. Touches outside the card go to the app
    // below; Kestrel's touch watcher reports them (section 14.1), and with [outside] the card learns of them too
    // (section 22.7.2).
    private fun params(top: Boolean, outside: Boolean) = LayoutParams(
        host.context.resources.displayMetrics.widthPixels - 2 * dp(16f).toInt(),
        LayoutParams.WRAP_CONTENT,
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or (if (outside) LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0),
        PixelFormat.TRANSLUCENT,
    ).apply {
```

- [ ] **Step 4: The offer's choices and card, and the shared keys**

In `app/src/main/res/values/strings_card.xml`, after `    <string name="card_reply">Reply…</string>` add:

```xml
    <string name="card_ask">Ask</string>
    <string name="card_dismiss">Dismiss</string>
```

In `OwnerCard.kt`, after the choice `Reply`:

```kotlin
    data object Reply : CardChoice {
        override val answer: ChannelAnswer? = null
        override val label: Int = R.string.card_reply
    }
```

add:

```kotlin

    /** The "Ask Kestrel?" offer's Ask (design spec, section 22.7.2). */
    data object Ask : CardChoice {
        override val answer: ChannelAnswer = ChannelAnswer.Yes
        override val label: Int = R.string.card_ask
    }

    /** The "Ask Kestrel?" offer's Dismiss. */
    data object Dismiss : CardChoice {
        override val answer: ChannelAnswer = ChannelAnswer.No
        override val label: Int = R.string.card_dismiss
    }

    /**
     * A touch anywhere but on the card, which answers only a card that [OwnerCard.endsOnTouchElsewhere] (section 22.7.2).
     * It is no button, so it has no label and no answer of its own.
     */
    data object Elsewhere : CardChoice {
        override val answer: ChannelAnswer? = null
        override val label: Int? = null
    }
```

In the KDoc of `OwnerCard`, replace ` * (0: any number). toString prints no words.` with ` * (0: any number). With [endsOnTouchElsewhere], a touch outside the card answers it ([CardChoice.Elsewhere]). toString prints\n * no words.`; replace:

```kotlin
    val numberPad: Boolean = false,
    val highest: Int = 0,
) {
```

with:

```kotlin
    val numberPad: Boolean = false,
    val highest: Int = 0,
    val endsOnTouchElsewhere: Boolean = false,
) {
```

replace:

```kotlin
    fun takes(choice: CardChoice): Boolean =
        choice in choices || (numberPad && choice is CardChoice.Pick && choice.number >= 1 && (highest == 0 || choice.number <= highest))
```

with:

```kotlin
    fun takes(choice: CardChoice): Boolean =
        choice in choices || (numberPad && choice is CardChoice.Pick && choice.number >= 1 && (highest == 0 || choice.number <= highest)) ||
            (endsOnTouchElsewhere && choice == CardChoice.Elsewhere)
```

replace `        "OwnerCard(key=$key, text=${text.length} chars, choices=$choices, picks=${picks.size}, question=$question, kind=$kind, numberPad=$numberPad, highest=$highest)"` with `        "OwnerCard(key=$key, text=${text.length} chars, choices=$choices, picks=${picks.size}, question=$question, kind=$kind, numberPad=$numberPad, highest=$highest, elsewhere=$endsOnTouchElsewhere)"`, and after:

```kotlin
        /** A hand-over's card (design 10.3): its sentence, Cancel and Continue. */
        fun handOver(key: Int, text: String): OwnerCard = OwnerCard(key, text, listOf(CardChoice.Cancel, CardChoice.Continue))
```

add:

```kotlin

        /**
         * The "Ask Kestrel?" offer's card (design spec, section 22.7.2): the phrase as the recogniser wrote it, Dismiss and
         * Ask, the button that asks last; a touch elsewhere ends it. [key] is one of Kestrel's own cards' ([OwnCardKeys]).
         */
        fun offer(key: Int, phrase: String): OwnerCard =
            OwnerCard(key, "Ask Kestrel: \"$phrase\"?", listOf(CardChoice.Dismiss, CardChoice.Ask), endsOnTouchElsewhere = true)
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/OwnCardKeys.kt`:

```kotlin
package dev.kestrel.app.conversation

import java.util.concurrent.atomic.AtomicInteger

/**
 * The keys of Kestrel's own cards, which no question of the conversation numbers: a hand-over's (design 10.3 of
 * sub-project 7) and an "Ask Kestrel?" offer's (design spec, section 22.7.2). They are negative, so that they never meet a
 * question's number, and one counter gives them all, so that two never meet each other. Any thread may call it.
 */
internal object OwnCardKeys {
    private val last = AtomicInteger()

    fun next(): Int = -last.incrementAndGet()
}
```

In `TextChannel.kt`, delete the line `    private val handOverKeys = AtomicInteger()`, replace `        val card = OwnerCard.handOver(-handOverKeys.incrementAndGet(), handOver.text)` with `        val card = OwnerCard.handOver(OwnCardKeys.next(), handOver.text)`, and delete the import `java.util.concurrent.atomic.AtomicInteger` when no other line of the file uses `AtomicInteger`.

In `OwnerSupport.kt`, in `AndroidOwnerSupport.card`, replace:

```kotlin
        return when (val end = session.ask(CardQuestion(card.key, card.text, labels, pad), status)) {
            is CardEnd.Tapped -> ScreenTap(card.choices[end.button], end.stamp)
            is CardEnd.Number -> ScreenTap(CardChoice.Pick(end.value), end.stamp)
            CardEnd.Withdrawn -> null
        }
```

with:

```kotlin
        return when (val end = session.ask(CardQuestion(card.key, card.text, labels, pad, outsideTouch = card.endsOnTouchElsewhere), status)) {
            is CardEnd.Tapped -> ScreenTap(card.choices[end.button], end.stamp)
            is CardEnd.Number -> ScreenTap(CardChoice.Pick(end.value), end.stamp)
            is CardEnd.TouchedOutside -> ScreenTap(CardChoice.Elsewhere, end.stamp)
            CardEnd.Withdrawn -> null
        }
```

- [ ] **Step 5: `CardOffers`, and Listening's offers in `AppGraph`**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/CardOffers.kt`:

```kotlin
package dev.kestrel.app.conversation

import dev.kestrel.app.listen.OfferCards
import dev.kestrel.app.orchestrator.Event
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The "Ask Kestrel?" offer's card (design spec, sections 22.7.2 and 22.7.3) through the card desk, on the path of every
 * other card ([cards]): Ask, Dismiss, and a touch anywhere else, which ends it. Each answer goes to the Orchestrator
 * through [send] as an event that names its offer, so that an answer to an offer that has ended changes nothing. [keys]
 * gives each card a key of Kestrel's own cards. One card shows at a time: a newer offer's withdraws an older one's.
 */
internal class CardOffers(
    private val cards: OwnerCards,
    private val scope: CoroutineScope,
    private val keys: () -> Int = OwnCardKeys::next,
    private val send: (Event) -> Unit,
) : OfferCards {
    private class Shown(val offer: Int, val job: Job)

    private val lock = Any()
    private var shown: Shown? = null

    override fun show(offer: Int, phrase: String) {
        val card = OwnerCard.offer(keys(), phrase)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val tap = cards.ask(card)
            send(
                when (tap.choice) {
                    CardChoice.Ask -> Event.OfferAnswered(offer, ask = true)
                    CardChoice.Elsewhere -> Event.OfferTouched(offer)
                    else -> Event.OfferAnswered(offer, ask = false)
                },
            )
        }
        val older = synchronized(lock) { shown.also { shown = Shown(offer, job) } }
        older?.job?.cancel()
        job.start()
    }

    override fun end(offer: Int) {
        val ending = synchronized(lock) { shown?.takeIf { it.offer == offer }?.also { shown = null } }
        ending?.job?.cancel()
    }

    override fun toString(): String = "CardOffers(shown=${synchronized(lock) { shown?.offer }})"
}
```

In `AppGraph.kt`, add the imports `dev.kestrel.app.conversation.CardOffers` in its sorted place (and `dev.kestrel.privacy.logs.ActivityEvent` and `dev.kestrel.privacy.logs.ActivityKind` when they are not imported yet), and in the construction of `Listening`, replace:

```kotlin
            // Section 8.5: after Off, the closed engines' memory goes back to the system.
            enginesClosed = { engineMemory.enginesClosed() },
        ).also(::keepScreenFresh).also(::converse).also(::followApps)
```

with:

```kotlin
            // Section 8.5: after Off, the closed engines' memory goes back to the system.
            enginesClosed = { engineMemory.enginesClosed() },
            // Section 22.7.2: the "Ask Kestrel?" offer's card goes through the card desk, and its answers back to Listening.
            offers = CardOffers(cardDesk, scope) { event -> listening.send(event) },
            // Section 22.7.4: the offers' counts in the activity log, without words.
            noteOffer = { note -> logs.post(ActivityEvent(ActivityKind.NOTE, note.text), scope) },
        ).also(::keepScreenFresh).also(::converse).also(::followApps)
```

- [ ] **Step 6: Run the JVM tests and build**

Run: `scripts\gradle.ps1 :core:screen:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`; `:core:screen` R₀; `:app` A₀ + 32, all passing, among them `OwnerCardTest#theOffersCardHasDismissAndAskAndEndsOnATouchElsewhere`, `CardDeskTest#aTouchElsewhereAnswersACardThatEndsOnItAndNoOther` and `CardOffersTest`'s two; `TextChannelTest`'s hand-over cases as before.

- [ ] **Step 7: Commit**

```powershell
git add core/screen/src/main/kotlin/dev/kestrel/screen/overlay/CardQuestion.kt core/screen/src/main/kotlin/dev/kestrel/screen/overlay/QuestionCard.kt app/src/main/kotlin/dev/kestrel/app/conversation/OwnCardKeys.kt app/src/main/kotlin/dev/kestrel/app/conversation/CardOffers.kt app/src/main/kotlin/dev/kestrel/app/conversation/OwnerCard.kt app/src/main/kotlin/dev/kestrel/app/conversation/OwnerSupport.kt app/src/main/kotlin/dev/kestrel/app/conversation/TextChannel.kt app/src/main/kotlin/dev/kestrel/app/AppGraph.kt app/src/main/res/values/strings_card.xml app/src/test/kotlin/dev/kestrel/app/conversation/CardOffersTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/OwnerCardTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/CardDeskTest.kt
git commit -m "app: the offer's card with Ask and Dismiss goes through the card desk, a touch outside it ends it, and its notes reach the activity log (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 6: The signals that end a standing offer

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/listen/OtherAudioWatch.kt`
- Modify: `core/screen/src/main/kotlin/dev/kestrel/screen/ScreenSession.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/OwnerSupport.kt`, `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`
- Test: `app/src/test/kotlin/dev/kestrel/app/listen/OtherAudioUsagesTest.kt` (new)

**Interfaces:**
- Consumes: `Event.ScreenSettled`, `Event.AgentFree`, `Event.OtherAudio`, `State.offer`, `State.agentFree` as an `AgentFreeApps` (Task 4).
- Produces: `ScreenSession.settled: SharedFlow<Unit>`; `OtherAudioUsages.playing(usages)`; `OtherAudioWatch(audio, changed).watch(on)`. Task 9's device tests rely on the three events arriving.

Counts: `:app` JVM A₀ + 33 (OtherAudioUsagesTest 1).

- [ ] **Step 1: Write the failing test**

Create `app/src/test/kotlin/dev/kestrel/app/listen/OtherAudioUsagesTest.kt`:

```kotlin
package dev.kestrel.app.listen

import android.media.AudioAttributes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which audio of another app leaves only the card's button (design D32 item 17 of sub-project 5; section 22.7.2). */
class OtherAudioUsagesTest {
    @Test
    fun mediaAndGameAudioCountAndKestrelsAssistantVoiceAndNotificationsDoNot() {
        assertTrue(OtherAudioUsages.playing(listOf(AudioAttributes.USAGE_ASSISTANT, AudioAttributes.USAGE_MEDIA)))
        assertTrue(OtherAudioUsages.playing(listOf(AudioAttributes.USAGE_GAME)))
        assertFalse(OtherAudioUsages.playing(listOf(AudioAttributes.USAGE_ASSISTANT, AudioAttributes.USAGE_NOTIFICATION)))
        assertFalse(OtherAudioUsages.playing(emptyList()))
    }
}
```

- [ ] **Step 2: Run it, and see it fail**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest --tests dev.kestrel.app.listen.OtherAudioUsagesTest; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference 'OtherAudioUsages'`.

- [ ] **Step 3: Other apps' audio, by one rule**

Create `app/src/main/kotlin/dev/kestrel/app/listen/OtherAudioWatch.kt`:

```kotlin
package dev.kestrel.app.listen

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Which audio counts as another app's media or game audio (design D32 item 17 of sub-project 5; design spec, section
 * 22.7.2): the one rule of the voice channel's confirmations and of the "Ask Kestrel?" offer. Kestrel's own voice uses the
 * assistant usage.
 */
internal object OtherAudioUsages {
    private val USAGES = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME)

    /** Whether one of the [usages] that play now is media or game audio. */
    fun playing(usages: List<Int>): Boolean = usages.any { it in USAGES }
}

/**
 * Follows whether another app plays media or game audio while Kestrel is on (section 22.7.2), through Android's playback
 * callback on the main thread, and reports each change through [changed], and the state once at the start of each watch.
 * The Orchestrator learns it as `Event.OtherAudio`, so that the rules read it without a binder call.
 */
internal class OtherAudioWatch(private val audio: AudioManager, private val changed: (Boolean) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    // Only the main thread uses these.
    private var watching = false
    private var last: Boolean? = null

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) = report(configs)
    }

    /** Watches while [on], and stops otherwise. Any thread may call it. */
    fun watch(on: Boolean) {
        main.post {
            if (on == watching) return@post
            watching = on
            if (on) {
                audio.registerAudioPlaybackCallback(callback, main)
                report(audio.activePlaybackConfigurations)
            } else {
                audio.unregisterAudioPlaybackCallback(callback)
                last = null
            }
        }
    }

    private fun report(configs: List<AudioPlaybackConfiguration>) {
        val now = OtherAudioUsages.playing(configs.map { it.audioAttributes.usage })
        if (now == last) return
        last = now
        changed(now)
    }

    override fun toString(): String = "OtherAudioWatch(watching=$watching)"
}
```

In `OwnerSupport.kt`, replace `    override fun playing(): Boolean = audio.activePlaybackConfigurations.any { it.audioAttributes.usage in OTHER_USAGES }` with `    override fun playing(): Boolean = OtherAudioUsages.playing(audio.activePlaybackConfigurations.map { it.audioAttributes.usage })`, delete the line `        val OTHER_USAGES = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME)`, delete the import `android.media.AudioAttributes`, and add the import `dev.kestrel.app.listen.OtherAudioUsages` in its sorted place.

- [ ] **Step 4: The screen layer says when it settled**

In `ScreenSession.kt`, add the imports `kotlinx.coroutines.channels.BufferOverflow`, `kotlinx.coroutines.flow.MutableSharedFlow` and `kotlinx.coroutines.flow.asSharedFlow` in their sorted places; after:

```kotlin
    /** Emits when the owner touches the screen while the touch watcher runs (design spec, section 14.1). */
    val ownerTouches: SharedFlow<Unit> get() = watcher.ownerTouches
```

add:

```kotlin

    private val settledScreens = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Emits after each snapshot that the session built for a settled change of the screen (design spec, section 9.2),
     * while [keepFresh], the numbers, the labels or "Which one?" make it follow the screen; `:app` reads the focus of a
     * standing "Ask Kestrel?" offer again then (section 22.7.2).
     */
    val settled: SharedFlow<Unit> = settledScreens.asSharedFlow()
```

and in the watcher of `init`, replace:

```kotlin
                try {
                    onScreenSettled(snapshots.current().snapshot)
                } catch (e: CancellationException) {
```

with:

```kotlin
                try {
                    onScreenSettled(snapshots.current().snapshot)
                    settledScreens.tryEmit(Unit)
                } catch (e: CancellationException) {
```

- [ ] **Step 5: `AppGraph` sends the three signals**

In `AppGraph.kt`, add the imports `android.media.AudioManager`, `dev.kestrel.app.listen.OtherAudioWatch`, `dev.kestrel.safety.AgentFreeApps`, `kotlinx.coroutines.ExperimentalCoroutinesApi`, `kotlinx.coroutines.flow.emptyFlow` and `kotlinx.coroutines.flow.flatMapLatest` where they are not imported yet, in their sorted places; replace `        ).also(::keepScreenFresh).also(::converse).also(::followApps)` with `        ).also(::keepScreenFresh).also(::converse).also(::followApps).also(::followOffers)`; and after the function `followApps` add:

```kotlin

    /** Whether another app plays media or game audio, while Kestrel is on (section 22.7.2). */
    private val otherAudio: OtherAudioWatch by lazy {
        OtherAudioWatch(appContext.getSystemService(AudioManager::class.java)) { playing -> listening.send(Event.OtherAudio(playing)) }
    }

    // Section 22.7.2: what can end a standing "Ask Kestrel?" offer reaches the Orchestrator: each settled screen while an
    // offer stands (what has the focus and the app in front), the agent-free list from the settings, and other apps' audio
    // while Kestrel is on.
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun followOffers(listening: Listening) {
        scope.launch {
            screen.flatMapLatest { it?.settled ?: emptyFlow() }.collect {
                if (listening.state.value.offer != null) listening.send(Event.ScreenSettled)
            }
        }
        scope.launch {
            settings.observe(SettingKeys.AGENT_FREE_APPS)
                .catch { error -> if (error is Exception) reportFailure("Reading the agent-free apps", error) else throw error }
                .collect { changes -> listening.send(Event.AgentFree(AgentFreeApps.from(changes))) }
        }
        scope.launch { listening.kestrelOn.collect { on -> otherAudio.watch(on) } }
    }
```

- [ ] **Step 6: Run the JVM tests and build**

Run: `scripts\gradle.ps1 :core:screen:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`; `:core:screen` R₀; `:app` A₀ + 33, all passing.

- [ ] **Step 7: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/listen/OtherAudioWatch.kt core/screen/src/main/kotlin/dev/kestrel/screen/ScreenSession.kt app/src/main/kotlin/dev/kestrel/app/conversation/OwnerSupport.kt app/src/main/kotlin/dev/kestrel/app/AppGraph.kt app/src/test/kotlin/dev/kestrel/app/listen/OtherAudioUsagesTest.kt
git commit -m "app: a settled screen, the agent-free list and other apps' audio reach the Orchestrator, so that a change ends a standing offer (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 7: The switch "Offer to ask Kestrel"

**Files:**
- Modify: `app/src/main/kotlin/dev/kestrel/app/settings/ListeningPage.kt`, `app/src/main/res/values/strings.xml`, `app/src/androidTest/kotlin/dev/kestrel/app/settings/SettingsAppTest.kt`

**Interfaces:**
- Consumes: `ListeningOptions.offerToAsk` (Task 4).
- Produces: the strings `listening_offer_to_ask` and `listening_offer_to_ask_detail`, which Task 11's device run checks through `SettingsAppTest#theListeningPageChangesTheOptions`.

Counts: none new (`SettingsAppTest#theListeningPageChangesTheOptions` checks the switch too).

- [ ] **Step 1: Let the device test expect the switch**

In `SettingsAppTest.kt`, in `theListeningPageChangesTheOptions`, replace:

```kotlin
        compose.onNodeWithText(text(R.string.listening_earbud_microphone)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.listening_earbud_microphone)).assertIsOn()
        compose.onNodeWithText(text(R.string.listening_wake_up_stay_off)).assertIsSelected()
        assertEquals(
            ListeningOptions(WakeUpMode.STAY_OFF, pauseAfterSilence = true, callCommands = true, earbudMicrophone = true),
            data.listening.value,
        )
```

with:

```kotlin
        compose.onNodeWithText(text(R.string.listening_earbud_microphone)).performScrollTo().performClick()
        // Design spec, section 22.7.2: the offer is on by default.
        compose.onNodeWithText(text(R.string.listening_offer_to_ask)).performScrollTo().assertIsOn().performClick()

        compose.onNodeWithText(text(R.string.listening_earbud_microphone)).assertIsOn()
        compose.onNodeWithText(text(R.string.listening_offer_to_ask)).assertIsOff()
        compose.onNodeWithText(text(R.string.listening_wake_up_stay_off)).assertIsSelected()
        assertEquals(
            ListeningOptions(WakeUpMode.STAY_OFF, pauseAfterSilence = true, callCommands = true, earbudMicrophone = true, offerToAsk = false),
            data.listening.value,
        )
```

- [ ] **Step 2: Build the device tests, and see them fail to compile**

Run: `scripts\gradle.ps1 :app:assembleDebugAndroidTest; scripts\gradle.ps1 --stop`
Expected: the compilation fails with `Unresolved reference 'listening_offer_to_ask'`.

- [ ] **Step 3: The switch on the page**

In `app/src/main/res/values/strings.xml`, after the line `    <string name="listening_earbud_microphone_detail">…</string>` (the one that starts with `    <string name="listening_earbud_microphone_detail">`) add:

```xml
    <string name="listening_offer_to_ask">Offer to ask Kestrel</string>
    <string name="listening_offer_to_ask_detail">When you say a task that starts with \"open\" or \"launch\" without \"Kestrel\", Kestrel offers for 8 seconds to ask its agent. It asks only after you tap Ask or say \"Kestrel, yes\"; until then nothing leaves the phone.</string>
```

In `ListeningPage.kt`, replace the KDoc's first sentence:

```kotlin
/**
 * The page "Listening and activation" (design spec, sections 8.5 to 8.8 and 15): what Kestrel does after an unlock, the
 * pause after 30 s without speech, the commands during a call and the earbud microphone, which all count at once, and
```

with:

```kotlin
/**
 * The page "Listening and activation" (design spec, sections 8.5 to 8.8, 15 and 22.7.2): what Kestrel does after an
 * unlock, the pause after 30 s without speech, the commands during a call, the earbud microphone and the offer to ask
 * Kestrel, which all count at once, and
```

and replace:

```kotlin
    OptionSwitch(
        R.string.listening_earbud_microphone,
        R.string.listening_earbud_microphone_detail,
        options?.earbudMicrophone,
    ) { on -> change { it.copy(earbudMicrophone = on) } }
```

with:

```kotlin
    OptionSwitch(
        R.string.listening_earbud_microphone,
        R.string.listening_earbud_microphone_detail,
        options?.earbudMicrophone,
    ) { on -> change { it.copy(earbudMicrophone = on) } }
    OptionSwitch(R.string.listening_offer_to_ask, R.string.listening_offer_to_ask_detail, options?.offerToAsk) { on ->
        change { it.copy(offerToAsk = on) }
    }
```

- [ ] **Step 4: Build, lint and run the JVM tests**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL`; `:app` A₀ + 33; no new lint finding. The device test runs in Task 11.

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/settings/ListeningPage.kt app/src/main/res/values/strings.xml app/src/androidTest/kotlin/dev/kestrel/app/settings/SettingsAppTest.kt
git commit -m "app: the page 'Listening and activation' has the switch 'Offer to ask Kestrel', on by default (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 8: The corpus's lines for the offer, and their verdicts

**Files:**
- Modify: `corpus/commands.txt`, `corpus/scenes.txt`, `app/src/debug/kotlin/dev/kestrel/app/debug/CorpusVerdict.kt`, `app/src/debug/kotlin/dev/kestrel/app/debug/EvalHooks.kt`, `scripts/lib/Corpus.ps1`, `scripts/voice-eval.ps1`
- Test: `core/commands/src/test/kotlin/dev/kestrel/commands/CorpusTest.kt`, `app/src/testDebug/kotlin/dev/kestrel/app/debug/CorpusVerdictTest.kt`, `scripts/tests/Corpus.Tests.ps1`

**Interfaces:**
- Consumes: `InstantRouting.route`, `TaskPhrase` (Task 1); `OfferAnswers`, `Requests` (Task 4).
- Produces: the lines `c316` to `c323` in the groups `offer` and `offer-answer`, the scene `offer-apps`; `CorpusVerdict.OFFER`, `OFFER_ANSWER` and `CorpusVerdict.offer`; the hook voice-eval's `offer=` field; the totals' `Offers` and `RightOffers`, and the summary's line "Offer lines read as intended", which `scripts\voice-eval.ps1` prints apart from the instant commands' share (plan R3 runs it). The offer lines are no instant commands: `CorpusVerdict.command` gives them `-`, so that they change neither "Commands that lead to the correct action" nor the A71's comparison of the commands through the air (`ExpectHooks`, which reads `command` only).

Counts: `:core:commands` C₀ + 5 (CorpusTest + 1); `:app` JVM A₀ + 34 (CorpusVerdictTest + 1); Pester P₀ + 1 (one new case in `Corpus.Tests.ps1`; the other cases' expectations change, not their count).

- [ ] **Step 1: Write the failing tests**

In `CorpusTest.kt`, add after `conversationAndDictationStayBare`:

```kotlin
    // Design spec, sections 16.4 and 22.7.2: each line of the group offer is a task phrase of its kind with the apps of
    // its scene, and the group offer-answer holds the four answers.
    @Test
    fun everyOfferLineIsATaskPhraseOfItsKindWithItsScenesApps() {
        val scene = File("../../corpus/scenes.txt").readLines(Charsets.UTF_8).single { it.startsWith("scene offer-apps |") }
        val apps = InstalledApps(scene.substringAfter('|').split(';').map { App(it.trim()) }, WorkProfile.ABSENT)
        val kinds = lines.filter { it[1] == "offer" }.associate { it[0] to (InstantRouting.route(it[6], apps, dictating = false) as? TaskPhrase)?.kind }

        assertEquals(
            mapOf(
                "c316" to TaskPhrase.Kind.APP_AND_TASK, "c317" to TaskPhrase.Kind.APP_AND_TASK,
                "c318" to TaskPhrase.Kind.NO_APP, "c319" to TaskPhrase.Kind.NO_APP,
            ),
            kinds,
        )
        assertEquals(4, lines.count { it[1] == "offer-answer" })
    }

    private data class App(override val label: String, override val work: Boolean = false) : InstalledApp
```

In `CorpusVerdictTest.kt`, add this test at the end of the class body:

```kotlin
    // Design spec, sections 16.4 and 22.7.2: a phrase that gets the offer stays a task phrase of its kind, and an answer in
    // an offer is the same answer. Both are judged apart from the instant commands, which they are not.
    @Test
    fun anOfferLineStaysATaskPhraseOfItsKindAndAnAnswerInAnOfferIsTheSameAnswer() {
        val apps = listOf("Gmail", "Chrome", "Clock")

        assertEquals("1", CorpusVerdict.offer("offer", "Open Gmail and find emails from Turkish Airlines.", "Open Gmail and find emails from Turkish airlines", apps))
        assertEquals("0", CorpusVerdict.offer("offer", "Open Gmail and find emails from Turkish Airlines.", "Open Gmail.", apps))
        assertEquals("1", CorpusVerdict.offer("offer", "Open the email from Turkish Airlines.", "Open the e-mail from Turkish Airlines.", apps))
        assertEquals("1", CorpusVerdict.offer("offer-answer", "Kestrel, yes.", "Kestral, yes", emptyList()))
        assertEquals("0", CorpusVerdict.offer("offer-answer", "Kestrel, yes.", "Yes.", emptyList()))
        assertEquals("1", CorpusVerdict.offer("offer-answer", "No thanks.", "No, thanks.", emptyList()))
        assertNull(CorpusVerdict.offer("appendix", "Go back.", "Go back.", emptyList()))
        assertEquals("-", CorpusVerdict.command("offer", "Open Gmail and find emails from Turkish Airlines.", "Open Gmail and find emails from Turkish airlines", apps, emptyList()))
        assertEquals("-", CorpusVerdict.command("offer-answer", "Kestrel, yes.", "Kestrel, yes.", emptyList(), emptyList()))
    }

(Add the import `org.junit.Assert.assertNull` to `CorpusVerdictTest.kt` if it lacks it.)
```

- [ ] **Step 2: Run them, and see them fail**

Run: `scripts\gradle.ps1 :core:commands:test --tests dev.kestrel.commands.CorpusTest :app:testDebugUnitTest --tests dev.kestrel.app.debug.CorpusVerdictTest; scripts\gradle.ps1 --stop`
Expected: `CorpusTest#everyOfferLineIsATaskPhraseOfItsKindWithItsScenesApps` fails (no scene `offer-apps`), and `:app`'s compilation fails with `Unresolved reference 'offer'` for `CorpusVerdict.offer`.

- [ ] **Step 3: The lines and the scene**

In `corpus/commands.txt`, replace the header's lines:

```text
#   group     appendix (Appendix A's instant commands, and bare labels and numbers), own (Kestrel's own phrases),
#             answer (answers to "Yes?"), task (tasks with Kestrel's name), confusable (phrases near Kestrel's words),
#             call (the call commands), conversation (speech that is no command, which Kestrel must ignore) or
#             dictation (dictated text with spoken punctuation, typed into a field)
```

with:

```text
#   group     appendix (Appendix A's instant commands, and bare labels and numbers), own (Kestrel's own phrases),
#             answer (answers to "Yes?"), task (tasks with Kestrel's name), confusable (phrases near Kestrel's words),
#             call (the call commands), conversation (speech that is no command, which Kestrel must ignore),
#             dictation (dictated text with spoken punctuation, typed into a field), offer (unnamed "open" phrases that
#             get the "Ask Kestrel?" offer, design spec section 22.7.2) or offer-answer (the answers in an offer)
```

replace:

```text
# mind", "forget it" and "nothing" end the wait. For the groups appendix, conversation and dictation, the evaluation also
# checks the instant command (design spec, section 16.4): the transcript must lead to the action that the text leads to,
# with the labels that corpus\scenes.txt gives the line; a conversation line must stay bare speech, and a dictation line
# must type the same words and punctuation as its text.
```

with:

```text
# mind", "forget it" and "nothing" end the wait. For the groups appendix, conversation and dictation, the evaluation also
# checks the instant command (design spec, section 16.4): the transcript must lead to the action that the text leads to,
# with the labels that corpus\scenes.txt gives the line; a conversation line must stay bare speech, and a dictation line
# must type the same words and punctuation as its text. An offer line must stay a task phrase of its text's kind, with its
# scene's labels as the launcher's apps, and an offer-answer line must be the same answer to the offer (section 22.7.2).
```

and add at the end of the file:

```text
c316 | offer | idle | 0 | Other | 0 | Open Gmail and find emails from Turkish Airlines.
c317 | offer | idle | 0 | Other | 0 | Open Chrome and search for the weather in Novi Sad.
c318 | offer | idle | 0 | Other | 0 | Open the email from Turkish Airlines.
c319 | offer | idle | 0 | Other | 0 | Launch the app that plays my podcasts.
c320 | offer-answer | idle | 1 | Task | 0 | Kestrel, yes.
c321 | offer-answer | idle | 1 | Task | 0 | Kestrel, ask.
c322 | offer-answer | idle | 0 | Other | 0 | Yes.
c323 | offer-answer | idle | 0 | Other | 0 | No thanks.
```

In `corpus/scenes.txt`, add at the end of the file:

```text
# The launcher's apps of the offer lines (design spec, section 22.7.2): the evaluation hook judges each line's route with
# these as the installed apps.
scene offer-apps | Gmail; Chrome; Clock; Calendar; Google Maps
line c316 | offer-apps
line c317 | offer-apps
line c318 | offer-apps
line c319 | offer-apps
```

- [ ] **Step 4: The verdicts of the two groups, apart from the instant commands**

The offer's lines are no instant commands, so their verdict is its own field and its own line of the summary: the share
of instant commands that lead to the correct action stays the share of section 16.4's commands, and the offer's share
is measured next to it.

In `CorpusVerdict.kt`, replace the whole file with:

```kotlin
package dev.kestrel.app.debug

import dev.kestrel.app.orchestrator.OfferAnswer
import dev.kestrel.app.orchestrator.OfferAnswers
import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandParser
import dev.kestrel.commands.Commands
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.InstantRouting
import dev.kestrel.commands.TaskPhrase
import dev.kestrel.commands.WorkProfile

/**
 * Whether what Kestrel heard leads to the action that a corpus line's text leads to (design spec, section 16.4), for the
 * hooks voice-eval and voice-expect, so that the A71's lines through the air count as the emulator's do (plan 4E): 1 or
 * 0, and - for a group without instant commands. A conversation line must stay bare speech, which acts on nothing; a
 * dictation line must stay bare and type the same words and punctuation as the text; an appendix line must be the same
 * command, with the same of the scene's [labels] and the same of the [contacts]. The lines of the "Ask Kestrel?" offer
 * (section 22.7.2) are no instant commands, and [offer] judges them apart: an offer line must stay a task phrase of the
 * text's kind, with the scene's labels as the launcher's apps, and an offer-answer line must be the same answer to the
 * offer.
 */
internal object CorpusVerdict {
    /** The groups of corpus\commands.txt whose lines are instant commands, speech that must stay bare, and dictation. */
    const val APPENDIX = "appendix"
    const val CONVERSATION = "conversation"
    const val DICTATION = "dictation"

    /** The groups of the offer's phrases and of the answers in an offer (section 22.7.2). */
    const val OFFER = "offer"
    const val OFFER_ANSWER = "offer-answer"

    fun command(group: String, expected: String, heard: String, labels: List<String>, contacts: List<String>): String {
        val said = CommandParser.parse(heard)
        val right = when (group) {
            CONVERSATION -> said == null || said is Command.Bare
            DICTATION -> said is Command.Bare && Commands.sameDictation(expected, heard)
            APPENDIX -> {
                val wanted = CommandParser.parse(expected)
                wanted != null && said != null && Commands.sameAction(wanted, said, labels, contacts)
            }
            else -> return "-"
        }
        return if (right) "1" else "0"
    }

    /** 1 or 0 for a line of the groups [OFFER] and [OFFER_ANSWER], or null for a line of any other group. */
    fun offer(group: String, expected: String, heard: String, labels: List<String>): String? {
        val right = when (group) {
            OFFER -> {
                val apps = InstalledApps(labels.map(::LauncherApp), WorkProfile.ABSENT)
                val wanted = InstantRouting.route(expected, apps, dictating = false) as? TaskPhrase
                wanted != null && (InstantRouting.route(heard, apps, dictating = false) as? TaskPhrase)?.kind == wanted.kind
            }
            OFFER_ANSWER -> answer(expected).let { it != null && answer(heard) == it }
            else -> return null
        }
        return if (right) "1" else "0"
    }

    // The answer to the offer in [text], with the name only where it starts the utterance (section 8.3).
    private fun answer(text: String): OfferAnswer? =
        Requests.read(text, spotted = false)?.let { OfferAnswers.read(text, named = false, it) }

    // An app of a scene, as the launcher shows it.
    private data class LauncherApp(override val label: String) : InstalledApp {
        override val work: Boolean get() = false
    }
}
```

In `EvalHooks.kt`, replace:

```kotlin
            group?.let { " command=${CorpusVerdict.command(it, expected, heard, labels, contacts)}" }.orEmpty()
```

with:

```kotlin
            group?.let { " command=${CorpusVerdict.command(it, expected, heard, labels, contacts)}" }.orEmpty() +
            group?.let { CorpusVerdict.offer(it, expected, heard, labels) }?.let { " offer=$it" }.orEmpty()
```

In `scripts/lib/Corpus.ps1`, in `New-EvalTotals`, after `        RightCommands = 0` add:

```powershell
        Offers = 0
        RightOffers = 0
```

in `Add-EvalResult`, after the block that counts `command`:

```powershell
    if ($Answer.Contains('command') -and $Answer.command -ne '-') {
        $Totals.Commands++
        if ($Answer.command -eq '1') { $Totals.RightCommands++ }
    }
```

add:

```powershell
    # The answer of a line of the "Ask Kestrel?" offer (design spec, section 22.7.2) says whether it reads as intended,
    # apart from the instant commands.
    if ($Answer.Contains('offer')) {
        $Totals.Offers++
        if ($Answer.offer -eq '1') { $Totals.RightOffers++ }
    }
```

in `Format-EvalSummary`, after the block:

```powershell
    if ($Totals.Commands -gt 0) {
        "Commands that lead to the correct action: $($Totals.RightCommands) of $($Totals.Commands) ($(Format-Percent $Totals.RightCommands $Totals.Commands) %)"
    }
```

add:

```powershell
    if ($Totals.Offers -gt 0) {
        "Offer lines read as intended: $($Totals.RightOffers) of $($Totals.Offers) ($(Format-Percent $Totals.RightOffers $Totals.Offers) %)"
    }
```

and in the comment above `Format-EvalSummary`, replace `# The lines that sum up an evaluation: the word error rate, the requests read as intended, the transcription times` with
`# The lines that sum up an evaluation: the word error rate, the requests read as intended, the instant commands and the
# offer's lines that read as intended, the transcription times`.

In `scripts/voice-eval.ps1`, in the header comment, replace `# to the correct action, the word error rates of the dictation and the task lines,` with `# to the correct action, apart from them the share of the "Ask Kestrel?" offer's lines read as intended, the word error
# rates of the dictation and the task lines,` (and rewrap the comment's next line so that no line passes 120
characters); after `$wrongCommands = [System.Collections.Generic.List[string]]::new()` add
`$wrongOffers = [System.Collections.Generic.List[string]]::new()`; after
`        if ($answer.command -eq '0') { $wrongCommands.Add($row.Id) }` add
`        if ($answer.offer -eq '0') { $wrongOffers.Add($row.Id) }`; replace `        if ($Show -and ($errors -gt 0 -or $answer.request -eq 'wrong' -or $answer.command -eq '0')) {` with
`        if ($Show -and ($errors -gt 0 -or $answer.request -eq 'wrong' -or $answer.command -eq '0' -or $answer.offer -eq '0')) {`; and after the line
`if ($wrongCommands.Count -gt 0) { Write-Host "Lines that did not lead to the correct action: $($wrongCommands -join ', ')" }` add
`if ($wrongOffers.Count -gt 0) { Write-Host "Offer lines that did not read as intended: $($wrongOffers -join ', ')" }`.

- [ ] **Step 5: The scripts' corpus tests expect the new lines and the offer's share**

In `scripts/tests/Corpus.Tests.ps1`, replace `        $rows.Count | Should -Be 315` with `        $rows.Count | Should -Be 323`, replace `        @($rows | Select-Object -ExpandProperty Id -Unique).Count | Should -Be 315` with `        @($rows | Select-Object -ExpandProperty Id -Unique).Count | Should -Be 323`, replace `        $lines.Count | Should -Be 21` (the scene lines of the repository's `scenes.txt`) with `        $lines.Count | Should -Be 25`, and after the line `        @($rows | Where-Object { $_.Group -eq 'dictation' }).Count | Should -Be 5` add:

```powershell
        @($rows | Where-Object { $_.Group -eq 'offer' }).Count | Should -Be 4
        @($rows | Where-Object { $_.Group -eq 'offer-answer' }).Count | Should -Be 4
```

(The 160 lines for the owner stay 160: the new lines are not marked for him.) After the case `It 'counts the commands that lead to the correct action, and leaves out the other lines'` add:

```powershell
    It 'counts the offer''s lines apart from the instant commands' {
        $totals = New-EvalTotals
        foreach ($offer in '1', '0', '1', '1') {
            Add-EvalResult -Totals $totals -Answer (ConvertFrom-HookAnswer "words=6 substitutions=0 deletions=0 insertions=0 request=ok read=Other millis=200 seconds=2.0 pss=900 parts=1 twice=0 command=- offer=$offer")
        }
        Add-EvalResult -Totals $totals -Answer (ConvertFrom-HookAnswer 'words=2 substitutions=0 deletions=0 insertions=0 request=ok read=Other millis=200 seconds=1.0 pss=900 parts=1 twice=0 command=1')

        $summary = Format-EvalSummary $totals
        $summary[2] | Should -BeExactly 'Commands that lead to the correct action: 1 of 1 (100.0 %)'
        $summary[3] | Should -BeExactly 'Offer lines read as intended: 3 of 4 (75.0 %)'
    }
```
- [ ] **Step 6: Run the tests and the scripts' tests**

Run: `scripts\gradle.ps1 :core:commands:test :app:testDebugUnitTest; scripts\gradle.ps1 --stop; scripts\test-scripts.ps1`
Expected: `BUILD SUCCESSFUL`; `:core:commands` C₀ + 5; `:app` A₀ + 34; `CorpusTest`'s and `CorpusVerdictTest`'s new tests pass; Pester P₀ + 1 cases, all passing, among them `counts the offer's lines apart from the instant commands`, and no PSScriptAnalyzer finding.

- [ ] **Step 7: Commit**

```powershell
git add corpus/commands.txt corpus/scenes.txt app/src/debug/kotlin/dev/kestrel/app/debug/CorpusVerdict.kt app/src/debug/kotlin/dev/kestrel/app/debug/EvalHooks.kt scripts/lib/Corpus.ps1 scripts/voice-eval.ps1 scripts/tests/Corpus.Tests.ps1 core/commands/src/test/kotlin/dev/kestrel/commands/CorpusTest.kt app/src/testDebug/kotlin/dev/kestrel/app/debug/CorpusVerdictTest.kt
git commit -m "corpus: the phrases that get the 'Ask Kestrel?' offer and the answers in it, with their verdicts measured apart from the instant commands (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 9: The device tests of section 22.7.4, and the sensitive fixture

**Files:**
- Create: `testapp/src/main/kotlin/dev/kestrel/testapp/SensitiveActivity.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/commands/OfferCommandsTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/voice/OfferTest.kt`
- Modify: `testapp/src/main/AndroidManifest.xml`, `testapp/src/main/res/values/ids_text.xml`, `app/src/androidTest/kotlin/dev/kestrel/app/commands/AppCommandsTest.kt`

**Interfaces:**
- Consumes: everything of Tasks 1 to 8; `CommandTests`, `ScreenServiceRule`, `TextFieldTests`, `TestFinger`, `AgentTests`, `ConversationTests`, `VoiceTests` and `ClipMicrophone` (device-test helpers); `CardPresser` (debug); `ScriptedModel` and `graph.roundModels.modelOverride`.
- Produces: `OfferCommandsTest` (9 tests in `dev.kestrel.app.commands`, which `scripts\command-test.ps1` runs), `OfferTest` (2 tests in `dev.kestrel.app.voice`, which `scripts\voice-test.ps1` runs), and `AppCommandsTest#anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech`, which now expects the offer that its first phrase gets and the end of it that its second phrase brings. Task 11 runs them.

Counts: `:app` device tests 524 + 11 (commands 112 + 9, voice 98 + 2). They run in Task 11; this task compiles them.

- [ ] **Step 1: The sensitive fixture**

In `testapp/src/main/res/values/ids_text.xml`, before `</resources>` add:

```xml
    <!-- SensitiveActivity's fields, for the "Ask Kestrel?" offer's tests (design spec, section 22.7.2). -->
    <item name="sensitive_name" type="id" />
    <item name="sensitive_card" type="id" />
    <item name="sensitive_secret" type="id" />
    <item name="sensitive_password" type="id" />
```

In `testapp/src/main/AndroidManifest.xml`, after:

```xml
        <activity
            android:name=".EditActivity"
            android:exported="true" />
```

add:

```xml
        <activity
            android:name=".SensitiveActivity"
            android:exported="true" />
```

Create `testapp/src/main/kotlin/dev/kestrel/testapp/SensitiveActivity.kt`:

```kotlin
package dev.kestrel.testapp

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The sensitive fields of the "Ask Kestrel?" offer's tests (design spec, section 22.7.2): a plain Name field, a Card
 * number field (the credentials category by its name, section 12.2), a Secret note that marks itself as data-sensitive
 * (from Android 14), and a Password field. A focusable Start button takes the first focus, so that no field has it, and
 * the keyboard stays hidden until a field asks for it. Started with `--es focus name|card|secret|password`, that field
 * takes the focus with the keyboard hidden. While the page is open, the broadcast [ACTION] with `--es change password`
 * turns the Name field into a password field and gives it the focus with the keyboard hidden, and with `--es change
 * focus` gives the Name field the focus and shows the keyboard. The status line says what changed.
 */
class SensitiveActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var name: EditText

    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = change(intent.getStringExtra(EXTRA_CHANGE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val page = fixturePage("Sensitive fixture")
        status = page.addStatus()
        val start = Button(this).apply {
            text = "Start"
            isFocusableInTouchMode = true
        }.also(page::addView)
        name = page.field(R.id.sensitive_name, "Name", InputType.TYPE_CLASS_TEXT)
        val card = page.field(R.id.sensitive_card, "Card number", InputType.TYPE_CLASS_TEXT)
        val secret = page.field(R.id.sensitive_secret, "Secret note", InputType.TYPE_CLASS_TEXT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) secret.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        val password = page.field(R.id.sensitive_password, "Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val focused = mapOf("name" to name, "card" to card, "secret" to secret, "password" to password)[intent.getStringExtra(EXTRA_FOCUS)]
        (focused ?: start).requestFocus()
        registerReceiver(changes, IntentFilter(ACTION), RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        unregisterReceiver(changes)
        super.onDestroy()
    }

    private fun LinearLayout.field(id: Int, hint: String, type: Int): EditText = EditText(context).apply {
        this.id = id
        this.hint = hint
        inputType = type
        isSingleLine = true
    }.also(::addView)

    private fun change(what: String?) {
        val keyboard = getSystemService(InputMethodManager::class.java)
        when (what) {
            "password" -> {
                name.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                name.requestFocus()
                keyboard.hideSoftInputFromWindow(name.windowToken, 0)
                status.text = "Name is a password field"
            }
            "focus" -> {
                name.requestFocus()
                keyboard.showSoftInput(name, InputMethodManager.SHOW_IMPLICIT)
                status.text = "Name has the focus"
            }
        }
    }

    companion object {
        const val ACTION = "dev.kestrel.testapp.SENSITIVE"
        const val EXTRA_CHANGE = "change"
        const val EXTRA_FOCUS = "focus"
    }
}
```

- [ ] **Step 2: The offer's command tests**

Create `app/src/androidTest/kotlin/dev/kestrel/app/commands/OfferCommandsTest.kt`:

```kotlin
package dev.kestrel.app.commands

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.commands.TextFieldTests.awaitFocus
import dev.kestrel.app.commands.TextFieldTests.awaitLine
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.ConversationTests
import dev.kestrel.app.conversation.InputIds
import dev.kestrel.app.debug.CardPress
import dev.kestrel.app.debug.CardPresser
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.app.orchestrator.OfferRules
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.TestFinger
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.commands.Outcome
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.overlay.CARD_TITLE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Ask Kestrel?" offer on the device (design spec, section 22.7.4), through the same path as speech: each text goes
 * to Kestrel's Orchestrator as a transcript without the name, as a TV would say it, unless it starts with "Kestrel". The
 * agent's rounds run plan 5A's ScriptedModel (`graph.roundModels.modelOverride`), so that no test calls a provider, and
 * the network log must get no entry while an offer stands. Like every command test, they run only through
 * scripts\command-test.ps1; a test that changes the agent-free list puts it back itself.
 */
@RunWith(AndroidJUnit4::class)
class OfferCommandsTest {
    @get:Rule(order = 0)
    val only = CommandTests.only

    @get:Rule(order = 1)
    val screen = ScreenServiceRule()

    private val graph get() = CommandTests.graph
    private var started = 0L

    @Before
    fun start() {
        CommandTests.start()
        started = System.currentTimeMillis()
        check(VoiceTests.waitUntil(15_000) { graph.listening.state.value.apps != null }) { "Kestrel did not read the launcher's apps" }
    }

    @After
    fun stop() {
        graph.roundModels.modelOverride = null
        CommandTests.stop()
        screen.shell("input keyevent KEYCODE_HOME")
    }

    @Test
    fun theOwnersPhraseShowsTheBarAndTheCardWithoutARequestAndKestrelYesStartsAGoalWithIt() {
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundModels.modelOverride = model
        try {
            val before = graph.conversations.view.value.command
            offer()
            Thread.sleep(3_000)
            assertEquals("A request left the phone while the offer stood", 0, networkEntries())
            assertEquals("The offer started a command", before, graph.conversations.view.value.command)

            CommandTests.send("Kestrel, yes")

            assertGoalWithThePhrase(before, model)
            awaitNote(OfferNote.SHOWN)
            awaitNote(OfferNote.ACCEPTED)
        } finally {
            graph.roundModels.modelOverride = null
            ConversationTests.close()
        }
    }

    @Test
    fun askOnTheCardStartsTheGoalToo() {
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundModels.modelOverride = model
        try {
            val before = graph.conversations.view.value.command
            offer()

            press(CardChoice.Ask)

            assertGoalWithThePhrase(before, model)
            awaitNote(OfferNote.ACCEPTED)
        } finally {
            graph.roundModels.modelOverride = null
            ConversationTests.close()
        }
    }

    // The ambient case: the phrase and then an unnamed "yes", as a TV says them, give no request, no conversation, no
    // record and so no allowance, and the offer times out at its one deadline, 8 s after it showed: the "yes", late in
    // its time, does not give it more.
    @Test
    fun anAmbientPhraseAndAnUnnamedYesStartNothingAndTheOfferTimesOut() {
        val before = graph.conversations.view.value.command
        offer()
        val seen = SystemClock.uptimeMillis()
        Thread.sleep(5_000)

        CommandTests.send("yes")

        check(VoiceTests.waitUntil(2_000) { screen.session.feedbackText?.startsWith("Say 'Kestrel, yes' or tap Ask.") == true }) {
            "The bar did not ask for the name"
        }
        assertNotNull("The unnamed yes ended the offer", graph.listening.state.value.offer)
        check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offer == null }) { "The offer did not time out" }
        val stood = SystemClock.uptimeMillis() - seen
        assertTrue("The offer stood $stood ms after it was seen, past its deadline", stood <= OfferRules.MILLIS + DEADLINE_SLACK_MILLIS)
        val view = graph.conversations.view.value
        assertNull("A conversation opened", view.id)
        assertEquals("A command started", before, view.command)
        assertTrue("A record was kept", view.records.isEmpty())
        assertEquals("A request left the phone", 0, networkEntries())
        assertFalse("The card stayed", screen.showsWindow(CARD_TITLE))
        awaitNote(OfferNote.TIMED_OUT)
        assertEquals(0, newNotes(OfferNote.ACCEPTED))
    }

    @Test
    fun noDismissATouchElsewhereAndTheTimeoutStartNothingAndLeaveNoRecord() {
        val before = graph.conversations.view.value.command
        val ends = listOf<Pair<String, () -> Unit>>(
            "no" to { CommandTests.send("no") },
            "Dismiss" to { press(CardChoice.Dismiss) },
            "a touch elsewhere" to ::touchElsewhere,
            "the timeout" to {},
        )
        for ((name, end) in ends) {
            offer()
            end()
            check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offer == null }) { "$name did not end the offer" }
            check(VoiceTests.waitUntil(3_000) { !screen.showsWindow(CARD_TITLE) }) { "The card stayed after $name" }
            assertEquals(name, before, graph.conversations.view.value.command)
            assertNull(name, graph.conversations.view.value.id)
        }
        awaitNote(OfferNote.DISMISSED, 2)
        awaitNote(OfferNote.ENDED, 1)
        awaitNote(OfferNote.TIMED_OUT, 1)
        assertEquals(0, networkEntries())
    }

    // With dictation on, the phrase is typed, in a password field spelled; with a goal open, unnamed speech is ignored,
    // because steering needs the name. No offer in any of them.
    @Test
    fun withDictationThePhraseIsTypedInAPasswordFieldSpelledAndWithAGoalOpenIgnored() {
        screen.open("EditActivity", "Edit fixture")
        assertEquals(Outcome.DONE, CommandTests.say("start editing Notes").outcome)
        screen.awaitFocus("text_notes")
        assertEquals(Outcome.DONE, CommandTests.say(PHRASE).outcome)
        screen.awaitLine("Notes: \"$PHRASE\" 48-48")
        assertEquals(Outcome.DONE, CommandTests.say("start editing Password").outcome)
        screen.awaitFocus("text_password")
        assertEquals(Outcome.DONE, CommandTests.say(PHRASE).outcome)
        screen.awaitLine("Password: 41 characters")
        assertNoOffer()

        val waits = List(5) { call("wait", null, null, null, "seconds" to 3, "reason" to "the page loads") }
        graph.roundModels.modelOverride = ScriptedModel(waits + call("fail", null, null, null, "reason" to "I stop here."))
        try {
            screen.open("CommandsActivity", "Commands fixture")
            CommandTests.send("Kestrel, wait for the page")
            check(VoiceTests.waitUntil(10_000) { graph.listening.state.value.goal != null }) { "No goal opened" }
            CommandTests.send(PHRASE)
            Thread.sleep(2_000)
            assertTrue("An instant command ran while the goal was open", CommandTests.noneEnded())
            assertNoOffer()
        } finally {
            graph.roundModels.modelOverride = null
            ConversationTests.close()
        }
    }

    // A sensitive field with the focus and the keyboard hidden, with dictation off for it, keeps the offer back by
    // privateInput alone, and the bar shows no heard words.
    @Test
    fun aSensitiveFieldWithTheFocusAndTheKeyboardHiddenGivesNoOffer() {
        for ((field, kind) in listOf("password" to SensitiveKind.PASSWORD, "card" to SensitiveKind.CREDENTIAL, "secret" to SensitiveKind.DATA_SENSITIVE)) {
            screen.open("SensitiveActivity", "Sensitive fixture", "--es focus $field")
            check(VoiceTests.waitUntil(5_000) { graph.commands.focus().privateInput == kind }) { "Kestrel did not see the $field field" }
            CommandTests.say("stop editing")
            check(VoiceTests.waitUntil(5_000) { graph.commands.focus().let { !it.dictating && !it.typing && it.privateInput == kind } }) {
                "The $field field is not focused with dictation off and the keyboard hidden"
            }

            assertEquals(field, Outcome.IGNORED, CommandTests.say(PHRASE).outcome)
            Thread.sleep(1_000)

            assertNoOffer()
            assertFalse(field, screen.session.feedbackText.orEmpty().contains("Turkish"))
        }
    }

    @Test
    fun aFieldThatBecomesAPasswordFieldOrGetsTheFocusEndsTheOfferAndItsWordsGo() {
        for (change in listOf("password", "focus")) {
            screen.open("SensitiveActivity", "Sensitive fixture")
            offer(stage = false)

            screen.shell("am broadcast -a dev.kestrel.testapp.SENSITIVE -p ${ScreenServiceRule.FIXTURES} --es change $change")

            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.offer == null }) { "The $change did not end the offer" }
            check(VoiceTests.waitUntil(3_000) { !screen.showsWindow(CARD_TITLE) }) { "The card stayed after the $change" }
            assertFalse(change, screen.session.feedbackText.orEmpty().contains("Turkish"))
        }
        awaitNote(OfferNote.ENDED, 2)
    }

    @Test
    fun anAgentFreeAppThatComesToTheFrontEndsTheOffer() {
        val stored = runBlocking { graph.settings.get(SettingKeys.AGENT_FREE_APPS) }
        try {
            screen.shell("am start -W -a android.settings.SETTINGS")
            check(VoiceTests.waitUntil(5_000) { graph.commands.focus().front == SETTINGS }) { "Settings did not come to the front" }
            runBlocking { graph.settings.set(SettingKeys.AGENT_FREE_APPS, stored.copy(added = stored.added + ScreenServiceRule.FIXTURES)) }
            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.agentFree.isAgentFree(ScreenServiceRule.FIXTURES) }) { "The list did not reach the rules" }
            offer(stage = false)

            screen.open("CommandsActivity", "Commands fixture")

            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.offer == null }) { "The agent-free app did not end the offer" }
            awaitNote(OfferNote.ENDED)
        } finally {
            runBlocking { graph.settings.set(SettingKeys.AGENT_FREE_APPS, stored) }
        }
    }

    @Test
    fun whileTheMediaFixturePlaysKestrelYesDoesNotAcceptAndAskDoes() {
        val model = ScriptedModel(listOf(call("fail", null, null, null, "reason" to "I stop here.")))
        graph.roundModels.modelOverride = model
        try {
            screen.open("MediaActivity", "Media fixture")
            check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.otherAudio }) { "Kestrel did not hear the fixture's audio" }
            val before = graph.conversations.view.value.command
            offer(stage = false)

            CommandTests.send("Kestrel, yes")
            check(VoiceTests.waitUntil(3_000) { screen.session.feedbackText?.startsWith("Another app plays audio, so tap Ask.") == true }) {
                "The bar did not ask for the button"
            }
            assertNotNull("The named yes ended the offer", graph.listening.state.value.offer)
            assertEquals("The named yes started a command", before, graph.conversations.view.value.command)
            press(CardChoice.Ask)

            assertGoalWithThePhrase(before, model)
        } finally {
            graph.roundModels.modelOverride = null
            screen.shell("am force-stop ${ScreenServiceRule.FIXTURES}")
            ConversationTests.close()
        }
    }

    // Says the phrase without the name; its bare speech acts on nothing, and the offer then stands with its words on the
    // bar and its card on the screen. [stage] opens the commands fixture first, whose labels the phrase does not name.
    private fun offer(stage: Boolean = true) {
        if (stage) screen.open("CommandsActivity", "Commands fixture")
        check(VoiceTests.waitUntil(12_000) { graph.listening.state.value.offerPause == null }) { "The pause after the last offer did not end" }
        val report = CommandTests.say(PHRASE)
        assertEquals("Bare", report.kind)
        assertEquals(Outcome.IGNORED, report.outcome)
        check(VoiceTests.waitUntil(5_000) { graph.listening.state.value.offer != null }) { "No offer; the state is ${graph.listening.state.value}" }
        check(VoiceTests.waitUntil(5_000) { screen.session.feedbackText?.startsWith("Ask Kestrel: \"$PHRASE\"?") == true }) { "The bar did not show the offer" }
        check(VoiceTests.waitUntil(5_000) { screen.showsWindow(CARD_TITLE) }) { "The card did not show" }
    }

    // Presses the offer's card's [choice] as the owner's tap, once the card is armed.
    private fun press(choice: CardChoice) {
        val presser = CardPresser(graph.cardDesk, InputIds::next)
        val pressed = VoiceTests.waitUntil(5_000) {
            val key = graph.cardDesk.open.value?.key ?: return@waitUntil false
            runBlocking { presser.press(key, null, choice) } == CardPress.PRESSED
        }
        check(pressed) { "The card's $choice was not pressed" }
    }

    // A finger's tap in the upper third of the screen, away from the card at the bottom.
    private fun touchElsewhere() {
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        TestFinger(screen.automation).use { finger -> runBlocking { finger.tap(metrics.widthPixels / 2, metrics.heightPixels / 3) } }
    }

    private fun assertGoalWithThePhrase(before: Int, model: ScriptedModel) {
        check(VoiceTests.waitUntil(5_000) { graph.conversations.view.value.command > before }) { "No goal started" }
        val ended = AgentTests.ended(graph.conversations.view.value.command)
        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        assertTrue("The model did not get the phrase as the owner's task", PHRASE in AgentTests.texts(model))
        assertEquals(PHRASE, graph.conversations.view.value.records.last().request)
        assertNull(graph.listening.state.value.offer)
    }

    private fun assertNoOffer() {
        assertNull(graph.listening.state.value.offer)
        assertEquals(0, newNotes(OfferNote.SHOWN))
    }

    // The network log's entries since this test started: none may come while an offer stands.
    private fun networkEntries(): Int = runBlocking { graph.logs.network() }.count { it.timestampMillis >= started }

    private fun newNotes(note: OfferNote): Int = runBlocking { graph.logs.activity() }.count { it.timestampMillis >= started && it.event.text == note.text }

    private fun awaitNote(note: OfferNote, count: Int = 1) =
        check(VoiceTests.waitUntil(5_000) { newNotes(note) == count }) { "The activity log has ${newNotes(note)} new '${note.text}', not $count" }

    private companion object {
        const val PHRASE = "Open Gmail and find emails from Turkish Airlines"
        const val SETTINGS = "com.android.settings"

        // How much later than its deadline the test may see an offer end: the polls of waitUntil and the step to the state.
        const val DEADLINE_SLACK_MILLIS = 1_500L
    }
}
```

- [ ] **Step 3: The existing test whose phrase now gets an offer**

`AppCommandsTest#anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech` says "open Clock and set an alarm for seven" and
then "open Clock and reply" without the name. Clock is installed, so the first is an app and a task: its bare speech
acts on nothing on the commands fixture, and it gets the offer. The second is another utterance, which ends that offer
(`OfferNote.ENDED`) and is routed as without it: bare speech again, whose own offer the 10 s pause keeps back. The test
still passed without a change, but it would no longer say what happens, so it now checks exactly that. In
`AppCommandsTest.kt`, add the import `org.junit.Assert.assertNull` in its sorted place, and replace:

```kotlin
    @Test
    fun anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech() {
        assertBareSpeech("open Clock and set an alarm for seven")
        assertBareSpeech("open Clock and reply")
    }
```

with:

```kotlin
    // Without the name, an "open" of an installed app with a task after it is bare speech, which acts on nothing here, so
    // it gets the "Ask Kestrel?" offer (design spec, section 22.7.2). The next phrase, another utterance, ends that offer
    // and is bare speech too, whose own offer the 10 s pause keeps back.
    @Test
    fun anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech() {
        val state = CommandTests.graph.listening.state
        assertBareSpeech("open Clock and set an alarm for seven")
        check(VoiceTests.waitUntil(5_000) { state.value.offer != null }) { "The phrase got no offer" }
        val first = checkNotNull(state.value.offer).number

        assertBareSpeech("open Clock and reply")

        assertNull("The second phrase got an offer", state.value.offer)
        assertEquals("The second phrase did not end the first offer", first, state.value.offerPause)
    }
```
- [ ] **Step 4: The offer with Kestrel's real engines**

Create `app/src/androidTest/kotlin/dev/kestrel/app/voice/OfferTest.kt`:

```kotlin
package dev.kestrel.app.voice

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import dev.kestrel.app.MainActivity
import dev.kestrel.app.conversation.ConversationTests
import dev.kestrel.app.debug.ClipMicrophone
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.app.orchestrator.OfferRules
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.voice.SAMPLE_RATE
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The "Ask Kestrel?" offer with the real engines, on Kestrel's own voice played through a stand-in microphone (design
 * spec, sections 22.7.2 and 22.7.4): an unnamed phrase and an unnamed "yes", as from a TV, start nothing, and the offer
 * ends at its one deadline, however long the recogniser takes for the "yes"; "Kestrel, yes" gives the phrase to the conversation as a spoken command. A test build runs no task without a test script, so the
 * command ends at once with a spoken sentence that says so (design D28 of sub-project 5).
 */
class OfferTest {
    private val graph = VoiceTests.graph
    private val listening = graph.listening
    private val clip = ClipMicrophone()
    private var started = 0L

    @Before
    fun setUp() {
        VoiceTests.assumeModels(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS)
        VoiceTests.grantListeningPermissions()
        ConversationTests.close()
        started = System.currentTimeMillis()
    }

    @After
    fun tearDown() {
        VoiceTests.stopListening()
    }

    @Test
    fun anUnnamedPhraseAndAnUnnamedYesStartNothing() {
        val phrase = VoiceTests.speech("Open the email from Turkish Airlines.")
        val yes = VoiceTests.speech("Yes.")
        val before = graph.conversations.view.value.command
        start()

        offer(phrase)
        val seen = SystemClock.uptimeMillis()
        clip.play(yes)

        check(VoiceTests.waitUntil(30_000) { listening.state.value.offer == null }) { "The offer did not end" }
        val stood = SystemClock.uptimeMillis() - seen
        assertTrue("The offer stood $stood ms after it was seen, past its deadline", stood <= OfferRules.MILLIS + DEADLINE_SLACK_MILLIS)
        assertEquals(before, graph.conversations.view.value.command)
        assertNull(graph.conversations.view.value.id)
        assertEquals(0, runBlocking { graph.logs.network() }.count { it.timestampMillis >= started })
        assertEquals(0, notes(OfferNote.ACCEPTED))
    }

    @Test
    fun kestrelYesGivesTheOfferedPhraseToTheConversationAsASpokenCommand() {
        val phrase = VoiceTests.speech("Open the email from Turkish Airlines.")
        val yes = VoiceTests.speech("Kestrel, yes.")
        val before = graph.conversations.view.value.command
        start()

        // The detector can miss the short first word of a clip and the spotter the name; an owner would say it again.
        repeat(PLAYS) {
            val offered = offer(phrase)
            clip.play(yes)
            if (VoiceTests.waitUntil(15_000) { graph.conversations.view.value.command > before }) {
                check(VoiceTests.waitUntil(30_000) { graph.conversations.outcome(before + 1) != null }) { "The command did not end" }
                val record = graph.conversations.view.value.records.last()
                assertEquals(offered, record.request)
                assertEquals(InputChannel.VOICE, record.channel)
                return
            }
            check(VoiceTests.waitUntil(30_000) { listening.state.value.offer == null && listening.state.value.offerPause == null }) {
                "The offer and its pause did not end"
            }
        }
        throw AssertionError("'Kestrel, yes' did not accept the offer after $PLAYS plays; the state is ${listening.state.value}")
    }

    private fun start() {
        // Kestrel is in front for the start, so that Android lets it start a foreground service of the type microphone.
        ActivityScenario.launch(MainActivity::class.java).use { VoiceTests.startListening(clip) }
        check(VoiceTests.waitUntil(15_000) { listening.state.value.apps != null }) { "Kestrel did not read the launcher's apps" }
    }

    // Plays [phrase] until an offer stands, and returns the offered words as the recogniser wrote them.
    private fun offer(phrase: FloatArray): String {
        repeat(PLAYS) {
            clip.play(phrase)
            if (VoiceTests.waitUntil(phrase.size * 1_000L / SAMPLE_RATE + 15_000) { listening.state.value.offer != null }) {
                return checkNotNull(listening.state.value.offer).phrase.text
            }
            check(VoiceTests.waitUntil(12_000) { listening.state.value.offerPause == null }) { "The pause did not end" }
        }
        throw AssertionError("No offer after $PLAYS plays; the state is ${listening.state.value}")
    }

    private fun notes(note: OfferNote): Int = runBlocking { graph.logs.activity() }.count { it.timestampMillis >= started && it.event.text == note.text }

    private companion object {
        const val PLAYS = 3

        // How much later than its deadline the test may see an offer end: the polls of waitUntil and the step to the state.
        const val DEADLINE_SLACK_MILLIS = 1_500L
    }
}
```

- [ ] **Step 5: Build the APKs**

Run: `scripts\gradle.ps1 :app:assembleDebug :app:assembleDebugAndroidTest :testapp:assembleDebug :app:lintDebug; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL` and no new lint finding; `git grep -c -E "^\s*@Test\b" -- app/src/androidTest` sums to 535 (commands 121, voice 100).

- [ ] **Step 6: Commit**

```powershell
git add testapp/src/main/kotlin/dev/kestrel/testapp/SensitiveActivity.kt testapp/src/main/AndroidManifest.xml testapp/src/main/res/values/ids_text.xml app/src/androidTest/kotlin/dev/kestrel/app/commands/OfferCommandsTest.kt app/src/androidTest/kotlin/dev/kestrel/app/voice/OfferTest.kt app/src/androidTest/kotlin/dev/kestrel/app/commands/AppCommandsTest.kt
git commit -m "test(app): the 'Ask Kestrel?' offer on the device, the ambient case and the sensitive fields included, and with the real engines (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 10: The spec and the docs

**Files:**
- Modify: `docs/superpowers/specs/2026-11-12-kestrel-design.md` (9.7, 16.4, 18.8's rows of 8C and 8G, 22.7.1, 22.7.3, Appendix A's test map), `docs/instant-commands.md`, `docs/testing.md`

**Interfaces:**
- Consumes: the names of Tasks 1 to 9.

Counts: none.

- [ ] **Step 1: Check what plan 8.0 wrote already**

Run: `foreach ($p in 'after the owner accepts an "Ask Kestrel?" offer with his name or the card''s button', 'gets the "Ask Kestrel?" offer (section 22.7.2)', 'the other is an "Ask Kestrel?" offer', 'while an "Ask Kestrel?" offer stands', '"Offer to ask Kestrel" (on by default, section 22.7.2)', 'An unnamed "open" phrase that is clearly a task gets the "Ask Kestrel?" offer') { "$((Select-String -Path docs\superpowers\specs\2026-11-12-kestrel-design.md -SimpleMatch -Pattern $p).Count) $p" }`
Expected: the first five lines start with `1` (sections 9.5, 8.3, 12.1, 8.9 and 15 carry the offer since plan 8.0), and the last with `2` (Appendix A's row of "Open [app]" and its paragraph after the table). Any other number: stop and ask the controller.

- [ ] **Step 2: Section 9.7, the private field**

In `docs/superpowers/specs/2026-11-12-kestrel-design.md`, replace:

```markdown
While one has the focus, the feedback bar shows "Typing in a password field." instead of the transcript, and its edits are never repeated or kept in the history.
```

with:

```markdown
While one has the focus, the feedback bar shows "Typing in a password field." instead of the transcript, and its edits are never repeated or kept in the history; while a field of the credentials category (section 12.2) or an element that marks itself as data-sensitive has the focus, it shows "Typing in a private field.", because Kestrel's check `privateInput` names all three (section 22.7.2).
```

- [ ] **Step 3: Section 16.4, the offer's lines**

Replace:

```markdown
dictated text with spoken punctuation; Kestrel's own phrases, answers to "Yes?", tasks with the name, phrases near Kestrel's words and the call commands.
```

with:

```markdown
dictated text with spoken punctuation; Kestrel's own phrases, answers to "Yes?", tasks with the name, phrases near Kestrel's words and the call commands; and the unnamed "open" phrases that get the "Ask Kestrel?" offer (group `offer`) with the answers in an offer (group `offer-answer`, section 22.7.2).
```

and replace:

```markdown
speech that is no command must stay bare speech, and dictation must type the same words and punctuation marks.
```

with:

```markdown
speech that is no command must stay bare speech, and dictation must type the same words and punctuation marks; a line of the group `offer` must stay a `TaskPhrase` of its text's kind, with its scene's labels as the launcher's apps, and a line of the group `offer-answer` must give the offer the same answer. The offer's lines are no instant commands: the evaluation reports their share as its own line ("Offer lines read as intended"), apart from the share of commands that lead to the correct action.
```

- [ ] **Step 4: The conversation screen's menu belongs to 8C (18.8 and 22.7.1)**

18.8 gives plan 8G "the conversation screen's menu", but the menu's one new entry is "Customizations" (22.7.1), which
opens the Customizations screen that plan 8C builds; 8G adds nothing to the menu, and 8G may run before 8C, so the entry
cannot be 8G's. In `docs/superpowers/specs/2026-11-12-kestrel-design.md`, in 18.8's row of 8G, replace
`the corpus's new lines; the spec's text of 8.3, 9.5 and 12.1; the conversation screen's menu |` with
`the corpus's new lines; the spec's text of 8.3, 9.5 and 12.1 |`; in the row of 8C, replace
``the Customizations screen with Instructions and Review (its window with `FLAG_SECURE`);`` with
``the Customizations screen with Instructions and Review (its window with `FLAG_SECURE`), and the conversation screen's menu entry "Customizations" that opens it (22.7.1);``;
and in 22.7.1, replace:

```markdown
- **The conversation screen** stays the launcher. Its menu gains "Customizations", its top bar the model picker (22.2.6), its text field the `/` list (22.6.3), and its transcript the steps (22.2).
```

with:

```markdown
- **The conversation screen** stays the launcher. Its menu gains "Customizations" (with the screen, plan 8C), its top bar the model picker (22.2.6), its text field the `/` list (22.6.3), and its transcript the steps (22.2).
```

Run: `foreach ($p in 'the spec''s text of 8.3, 9.5 and 12.1; the conversation screen''s menu', 'the conversation screen''s menu entry "Customizations" that opens it (22.7.1)', 'Its menu gains "Customizations" (with the screen, plan 8C)') { "$((Select-String -Path docs\superpowers\specs\2026-11-12-kestrel-design.md -SimpleMatch -Pattern $p).Count) $p" }`
Expected: the counts `0`, `1` and `1`.

- [ ] **Step 5: Section 22.7.3, the names that the code uses**

Replace:

```markdown
- `CardDesk` (`:app`) gains the offer's card, with its two buttons, answered on the same path as its other cards.
```

with:

```markdown
- `CardDesk` (`:app`) gains the offer's card, with its two buttons, answered on the same path as its other cards; a touch outside the card ends it, which the card's own window reports, so that the offer never shares the touch watcher of the instant commands and the goals.
- In the code (plan 8G): `InstantRouting.route` returns a `Route`, an instant command or a `TaskPhrase`; the offer's state, exclusions, ends and pause are `OfferRules` beside `Rules`, the answers `OfferAnswers`, and the rules read what has the focus once per event as `InputFocus`, whose `privateInput` comes from `SensitiveInput` in `:core:safety`, the definition that the credentials rule of section 12.2 reads too. A settled screen while an offer stands, the agent-free list and other apps' audio reach the rules as events. The activity log's entries are "Ask Kestrel offer: shown", "accepted", "dismissed", "ended" and "timed out".
```

- [ ] **Step 6: Appendix A's map of the device tests**

Replace:

```markdown
| General | Open [app]; Open apps; Open work [app] | `AppCommandsTest`; `SystemCommandsTest#openAppsShowsTheListOfAllApps`; `TextCommandsTest#anOpenSentenceThatNamesNoAppIsDictatedAndStartsNoGoal` and `#inAPhoneNumberFieldANearMissOfAnAppsNameOpensTheApp`; `InstantRoutingTest`, `OpenAppsTest`, `OpenRoutingTest`, `AppCatalogTest` and `TextFieldsTest` (JVM) |
```

with:

```markdown
| General | Open [app]; Open apps; Open work [app] | `AppCommandsTest`; `SystemCommandsTest#openAppsShowsTheListOfAllApps`; `TextCommandsTest#anOpenSentenceThatNamesNoAppIsDictatedAndStartsNoGoal` and `#inAPhoneNumberFieldANearMissOfAnAppsNameOpensTheApp`; the "Ask Kestrel?" offer: `OfferCommandsTest`, and `OfferTest` with the real engines; `InstantRoutingTest`, `OpenAppsTest`, `OpenRoutingTest`, `OfferRulesTest`, `OfferAnswersTest`, `AppCatalogTest` and `TextFieldsTest` (JVM) |
```

- [ ] **Step 7: The owner's docs**

In `docs/instant-commands.md`, replace:

```markdown
Kestrel ignores other speech without a word, because it may be meant for someone else; this includes an "open" phrase that names no installed app.
```

with:

```markdown
Kestrel ignores other speech without a word, because it may be meant for someone else; this includes an "open" phrase that names no installed app. When such a phrase is clearly a task, such as "Open Gmail and find emails from Turkish Airlines" or "Open the email from Turkish Airlines", Kestrel shows "Ask Kestrel?" with your words on the feedback bar and a card for 8 seconds: tap **Ask** or say "Kestrel, yes" (or "Kestrel, ask") in one go to give the task to Kestrel's agent, as if you had said "Kestrel" first; say "no" or tap **Dismiss** to drop it. A "yes" without the name never asks, so that a TV or another person cannot start a task, and while another app plays audio only **Ask** counts. Nothing leaves the phone before you accept. No offer comes while you dictate, while a text field has the keyboard up, while a password, card or other private field has the focus, while a goal runs, or in an agent-free app, and after an offer that you did not accept the next one waits 10 seconds. The switch "Offer to ask Kestrel" on the settings page "Listening and activation" turns it off.
```

In `docs/testing.md`, replace:

```markdown
about 315 English utterances, none of them private, among them the instant commands, speech that must stay bare and dictation,
```

with:

```markdown
about 323 English utterances, none of them private, among them the instant commands, speech that must stay bare, dictation, and the phrases that get the "Ask Kestrel?" offer with the answers in it,
```

- [ ] **Step 8: Commit**

```powershell
git add docs/superpowers/specs/2026-11-12-kestrel-design.md docs/instant-commands.md docs/testing.md
git commit -m "docs: the 'Ask Kestrel?' offer in the spec's 9.7, 16.4, 22.7.3 and Appendix A, the menu's entry with 8C in 18.8 and 22.7.1, and the owner's docs (plan 8G)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 11: The gate on kestrel-api37

This task runs on kestrel-api37 only, and calls no provider. It runs every suite that the plan touches: the JVM tests, lint, the audit and the scripts' tests; the instant commands, the offer's command tests among them; the voice tests, the offer's real-engine tests among them; `:app`'s other device tests, among them the settings page's switch, the conversation's cards and the screen's card; and the eval's dry suite and its multi-turn tasks, which must stay as they were (section 18.8). The controller gives it to an agent with a strict brief, which holds the controller's emulator lock for the whole task.

**Files:**
- Writes only `H:\Code\kestrel\.superpowers\sdd\plan-8g-owner-data.xml` (git-ignored there; Step 2 writes it and Step 8 deletes it) and the report's lines for `.superpowers\sdd\progress.md` (a delegated agent writes them into its report under "## Ledger lines", and the controller copies them).

**Interfaces:**
- Consumes: everything of Tasks 1 to 10; `scripts\cold-boot.ps1`, `scripts\install.ps1`, `scripts\command-test.ps1`, `scripts\voice-test.ps1`, `scripts\connected-test.ps1`, `scripts\eval.ps1` (never with `--live`), `scripts\hook.ps1`; `scripts\lib\Kestrel.ps1`'s `Assert-TestDevice`, `Test-KestrelAvdAnswer`, `Get-EmulatorWindowType` and `Connect-AccessibilityService`, and `scripts\lib\DeviceGuard.ps1`'s `Get-OwnerDataState`, `Compare-OwnerData` and `Format-OwnerDataState`.

Counts: none new; this task runs everything: `:core:commands` C₀ + 5, `:core:safety` S₀ + 2, `:core:screen` R₀, `:app` JVM A₀ + 34, Pester P₀ + 1, `:app`'s device tests 535 (commands 121, voice 100, others 314).

**How the task runs.** kestrel-api37 holds the owner's own Google account and Kestrel's Copilot profile, which cannot be made again without the owner. The agent follows these rules and the steps exactly:
- Only kestrel-api37: every command names `-s emulator-5554` (or the serial that `scripts\start-emulator.ps1` printed, when the controller's brief gives another) and starts with the emulator's exact check. No command goes to any other device.
- Only the commands of the steps. Never `adb install`, `adb uninstall`, `pm clear`, `pm uninstall`, a Gradle task that installs or runs device tests directly, `scripts\hook.ps1 provider-delete`, `--live`, `--record-baseline`, or anything that signs an account in or out or changes a profile.
- **The data check**, before Step 3, after each of Steps 3 to 8, and at the end: `. scripts\lib\Kestrel.ps1; . scripts\lib\Session.ps1; . scripts\lib\DeviceGuard.ps1; Use-KestrelToolchain; Assert-TestDevice -Serial emulator-5554; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; $before = Import-Clixml 'H:\Code\kestrel\.superpowers\sdd\plan-8g-owner-data.xml'; $changes = @(Compare-OwnerData -Serial emulator-5554 -Before $before -During 'plan 8G, Task 11'); if ($changes.Count) { $changes; Write-Error "The owner's data changed or could not be read: stop and report" -ErrorAction Stop }; "owner data: as before ($(Format-OwnerDataState $before 'emulator-5554'))"`. Expected: one line that starts with `owner data: as before`. Any other answer, or an error: stop at once, run no further command on the device, and report.
- **The cold boot.** Before each of Steps 4 to 7, run `scripts\cold-boot.ps1 -Serial emulator-5554` in a command of its own. Expected: `kestrel-api37 (emulator-5554) was cold-booted;` with the owner's data `as before`; it returns once the emulator passes the gates' health check. A gate's refusal for a degraded emulator is a failure of the step; for a busy one (another job runs there), wait for that job, never cold-boot.
- Stop at the first failure: an exit code other than 0, an answer that differs from a step's Expected, a crash that the step does not expect, a frozen emulator, or anything that the steps do not describe. Then run the data check, then Step 8, which puts kestrel-api37 back whatever ended the task, and report. Do not run anything again, retry or fix.
- Every command that runs Gradle takes `H:\Code\kestrel\.superpowers\sdd\gradle.lock` as the controller's brief says, and runs `scripts\gradle.ps1 --stop` before it lets the lock go.
- The report holds no words that Kestrel heard or said, no screen text, contact, number or e-mail address: only test names, counts, run lines' fields, exit codes, times and the hooks' answers of kinds and counts.

- [ ] **Step 1: Every JVM test, lint, the audit, the APKs and the scripts' tests**

Run: `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit :app:assembleDebugAndroidTest :testapp:assembleDebug; scripts\gradle.ps1 --stop; scripts\test-scripts.ps1`
Expected: `BUILD SUCCESSFUL` with `:core:commands` C₀ + 5, `:core:safety` S₀ + 2, `:core:screen` R₀ and `:app` A₀ + 34 tests, all passing, and the other modules as at the start; then Pester P₀ + 1 in PowerShell 7 and no PSScriptAnalyzer finding.

- [ ] **Step 2: The base**

Run: `. scripts\lib\Kestrel.ps1; . scripts\lib\Session.ps1; . scripts\lib\DeviceGuard.ps1; Use-KestrelToolchain; Assert-TestDevice -Serial emulator-5554; $adb = Get-Adb; if (-not (Test-KestrelAvdAnswer @(& $adb -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; $window = Get-EmulatorWindowType emulator-5554; "window: $window"; if ($window -ne 'headless') { Write-Error 'kestrel-api37 runs with its window: stop and report' -ErrorAction Stop }; $state = Get-OwnerDataState -Serial emulator-5554; Format-OwnerDataState $state 'emulator-5554'; if (-not $state.Profiles -or $state.Profiles.Profile -ne 'copilot' -or $state.Profiles.Credential -ne 'present') { Write-Error "kestrel-api37 does not show the owner's Copilot profile with its credential: stop and report" -ErrorAction Stop }; $state | Export-Clixml 'H:\Code\kestrel\.superpowers\sdd\plan-8g-owner-data.xml'; pwsh -NoProfile -File scripts\hook.ps1 -Serial emulator-5554 -Command voice-state; "accessibility: $(& $adb -s emulator-5554 shell settings get secure enabled_accessibility_services)"; "notification access: $("$(& $adb -s emulator-5554 shell settings get secure enabled_notification_listeners)" -match 'dev\.kestrel/dev\.kestrel\.datatools\.notifications\.KestrelNotificationListener')"; git status --short; git rev-parse HEAD; "plan built: $((Test-Path app\src\main\kotlin\dev\kestrel\app\orchestrator\OfferRules.kt) -and (Test-Path app\src\androidTest\kotlin\dev\kestrel\app\commands\OfferCommandsTest.kt) -and [bool](Select-String -Path docs\instant-commands.md -Pattern 'Offer to ask Kestrel' -Quiet))"`
Expected: `window: headless`; one line of `Format-OwnerDataState` with the default profile `copilot` and its credential `present`; the `voice-state` line's `mode=` and the accessibility setting (note both: Step 8 puts them back); `notification access: True` (a `False`: stop and report); no changed file in `app/`, `core/`, `testapp/`, `corpus/` or `scripts/`; HEAD at the commit of Task 10 or a later commit of `sp3`; `plan built: True`.

- [ ] **Step 3: Install this build and the fixture app**

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; $adb = Get-Adb; if (-not (Test-KestrelAvdAnswer @(& $adb -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; & $adb -s emulator-5554 logcat -c; scripts\install.ps1 -Serial emulator-5554; "exit: $LASTEXITCODE"; scripts\install.ps1 -Serial emulator-5554 -TestApp; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop; pwsh -NoProfile -File scripts\hook.ps1 -Serial emulator-5554 -Command state; Start-Sleep -Seconds 5; "kestrel crashes: $(@(& $adb -s emulator-5554 logcat -d | Select-String 'FATAL EXCEPTION' -Context 0,1 | Where-Object { "$($_.Context.PostContext)" -match 'Process: dev\.kestrel,' }).Count)"`
Expected: a `Success` line of `adb install` and `exit: 0` twice; `commit=<the HEAD of Step 2>` and `dirty=0` in the state; `kestrel crashes: 0`. Then the data check (an update keeps Kestrel's data).

- [ ] **Step 4: The instant commands, the offer's tests among them**

Run, after the cold boot: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\command-test.ps1 -Serial emulator-5554; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: `exit: 0`; 121 run, 0 failed, 0 skipped, among them `AppCommandsTest#anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech` with its offer and its end, and the nine of `OfferCommandsTest`: the owner's phrase with the bar, the card, no network entry and "Kestrel, yes"; Ask; the ambient case, which ends at its deadline; the four ends; dictation, the password field and the open goal; the sensitive fields with the keyboard hidden; the field that turns sensitive; the agent-free app; and the media fixture. The agent-free test puts the list back itself; command-test.ps1 puts back the device's state. Then the data check.

- [ ] **Step 5: The voice tests, the offer's among them**

Run, after the cold boot: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\voice-test.ps1 -Serial emulator-5554; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: `Voice tests: 100 run, 0 failed, 0 errors, 0 skipped.` and `exit: 0`, among them `OfferTest#anUnnamedPhraseAndAnUnnamedYesStartNothing` and `OfferTest#kestrelYesGivesTheOfferedPhraseToTheConversationAsASpokenCommand`. Then the data check.

- [ ] **Step 6: `:app`'s device tests outside the voice package**

Run, after the cold boot: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.notPackage=dev.kestrel.app.voice'; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: `BUILD SUCCESSFUL` and `exit: 0`; 435 run, 0 failed; the 121 command tests skip themselves without `kestrelCommands=true`, beside the tests that skipped at the base's full run; `SettingsAppTest#theListeningPageChangesTheOptions` passes with the switch, and the conversation's and the screen's card tests pass as before. Then the data check.

- [ ] **Step 7: The eval's dry suite and its multi-turn tasks, unchanged**

Run, after the cold boot: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; $adb = Get-Adb; $s = 'emulator-5554'; if (-not (Test-KestrelAvdAnswer @(& $adb -s $s emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; function Hook([string]$command, [string[]]$rest = @()) { pwsh -NoProfile -File scripts\hook.ps1 -Serial $s -Command $command @rest }; function Mode { [regex]::Match("$(Hook 'voice-state')", 'mode=(\w+)').Groups[1].Value }; function Listen { & $adb -s $s shell am start -W -n dev.kestrel/.app.conversation.screen.ConversationActivity | Out-Null; Start-Sleep -Seconds 3; Hook 'voice' @('-Send', 'toggle') | Out-Null; Start-Sleep -Seconds 10; & $adb -s $s shell input keyevent KEYCODE_HOME | Out-Null; "mode: $(Mode)" }; function Quiet { Hook 'voice' @('-Send', 'off') | Out-Null; Start-Sleep -Seconds 3; "mode: $(Mode)" }; Listen; scripts\eval.ps1 suite --device $s --runs 1; "suite exit: $LASTEXITCODE"; Quiet; Listen; scripts\eval.ps1 suite --device $s --multi-turn; "multi-turn exit: $LASTEXITCODE"; Quiet; "$(Hook 'conversation-state')"; "kestrel crashes: $(@(& $adb -s $s logcat -d | Select-String 'FATAL EXCEPTION' -Context 0,1 | Where-Object { "$($_.Context.PostContext)" -match 'Process: dev\.kestrel,' }).Count)"`
Expected: `mode: listening`; `suite exit: 0` and its 29 run lines with the `result=`, `end=`, `check=` and `reason=` of the newest dry suite in progress.md; `mode: off`; `mode: listening`; `multi-turn exit: 0` and each multi-turn run line `result=pass` as in the newest multi-turn run in progress.md; `mode: off`; `conversation-state` with `goal=none` and `request=none`; `kestrel crashes:` a number that only `resume-after-death`'s own crashes may make above 0. A difference: stop, run the data check and Step 8, and report it with the task's run line. Then the data check.

- [ ] **Step 8: Put kestrel-api37 back**

Run, with the mode and the accessibility setting of Step 2: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; $adb = Get-Adb; $s = 'emulator-5554'; if (-not (Test-KestrelAvdAnswer @(& $adb -s $s emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; $mode = '<the mode of Step 2>'; if ($mode -ne 'off') { & $adb -s $s shell am start -W -n dev.kestrel/.app.conversation.screen.ConversationActivity | Out-Null; Start-Sleep -Seconds 3; pwsh -NoProfile -File scripts\hook.ps1 -Serial $s -Command voice -Send toggle | Out-Null; Start-Sleep -Seconds 10; if ($mode -eq 'paused') { pwsh -NoProfile -File scripts\hook.ps1 -Serial $s -Command voice -Send pause | Out-Null; Start-Sleep -Seconds 3 }; & $adb -s $s shell input keyevent KEYCODE_HOME | Out-Null }; pwsh -NoProfile -File scripts\hook.ps1 -Serial $s -Command voice-state; Assert-TestDevice -Serial $s; "accessibility bound: $(Connect-AccessibilityService -Serial $s -Services '<the accessibility setting of Step 2>')"; "accessibility: $(& $adb -s $s shell settings get secure enabled_accessibility_services)"; $listener = 'dev.kestrel/dev.kestrel.datatools.notifications.KestrelNotificationListener'; if ("$(& $adb -s $s shell settings get secure enabled_notification_listeners)" -notmatch [regex]::Escape($listener)) { & $adb -s $s shell cmd notification allow_listener $listener }; "notification access: $("$(& $adb -s $s shell settings get secure enabled_notification_listeners)" -match [regex]::Escape($listener))"`
Expected: `mode=` with Step 2's mode; `accessibility bound: True` and the accessibility setting of Step 2; `notification access: True`. Then the data check, the last one of the task, and, when it says `owner data: as before`, `Remove-Item 'H:\Code\kestrel\.superpowers\sdd\plan-8g-owner-data.xml'`.

- [ ] **Step 9: The ledger's lines**

Write into the report, under "## Ledger lines": the commit of the run; the JVM counts of Step 1; command-test's, voice-test's and connected-test's run, failed and skipped counts; the dry suite's and the multi-turn tasks' result folders and pass counts; the number of owner-data checks, each `as before`. No device step writes the spec: plan 8I records the offer's counts from the emulator's runs (section 22.7.4).

---

## Counts at the end of this plan

From the counts measured at the start (C₀, S₀, R₀, A₀, P₀; at `586ef583` the sources hold 187, 165, 116 and 960 `@Test` annotations): `:core:commands` C₀ + 5 (192 annotations: `InstantRoutingTest` 3, `OpenAppsTest` 1, `CorpusTest` 1); `:core:safety` S₀ + 2 (167: `SensitiveInputTest` 2); `:core:screen` R₀ (116); `:app` JVM A₀ + 34 (994: `FocusReadingTest` 3, `ListeningTest` 3, `OfferRulesTest` 19, `OfferAnswersTest` 2, `OrchestratorTest` 1, `OwnerCardTest` 1, `CardDeskTest` 1, `CardOffersTest` 2, `OtherAudioUsagesTest` 1, `CorpusVerdictTest` 1); Pester P₀ + 1 (`Corpus.Tests.ps1`'s case of the offer's share; the other cases with the corpus's new counts); `:app`'s device tests 524 + 11 = 535 (`OfferCommandsTest` 9 in `dev.kestrel.app.commands`, which then has 121; `OfferTest` 2 in `dev.kestrel.app.voice`, which then has 100; `AppCommandsTest`'s changed test keeps its count).

**Amendment of 2026-11-30 (the fix round of Tasks 1 to 5's reviews):** the fixes add 5 tests. `:core:commands` C₀ + 6 (193: `InstantRoutingTest` 4); `:app` JVM A₀ + 38 (998: `OfferRulesTest` 20, `ListeningTest` 4, `OrchestratorTest` 2, `CardOffersTest` 3). The other counts do not change.

## Amendment of 2026-12-01: the whole-plan review's fixes

The whole-plan review of plan 8G (`.superpowers/sdd/review-8g-whole.md`, findings I1 to I3 and m1 to m8, and the two
minors of Task 8's review) found no Critical finding and confirmed the offer's security. The owner's controller decided
the open questions, and fix-8g-c made the changes below. Every security property stays: nothing reaches a provider before
the acceptance, an unnamed "yes" never accepts, the offer has one 8 s deadline, only the button counts during other
audio, the exclusions are checked at the route, the show and the acceptance, and an unknown focus fails closed. Spec
22.7.2, 22.7.3, 22.7.4, 9.7 and D53 say the same.

**Changes of behaviour** (they replace this plan's decisions "The answers, by the same rule as the conversation's",
""Kestrel" on its own, and then "yes", does not accept", the settled screen of "A change ends the offer through one
post-step check", and the private-input rule of "The bar"):
- **Unnamed speech that is no instant command leaves the offer standing (I1, with the controller's refinement of
  2026-12-01).** An unnamed utterance that is no answer (anything for the instant commands, and a "stop" or "cancel"
  that is no answer) and that `InstantRouting` reads as bare speech or a task phrase does nothing while the offer
  stands; the bar keeps the offer (`OfferRules.standsBy`, the one rule). An unnamed instant command runs as usual and
  ends the offer, as before 8G. The offer ends at its deadline, on "no", Dismiss, a touch elsewhere, an unnamed instant
  command, a command with the name or one of Kestrel's own requests (routed as without the offer), or an exclusion.
- **"Kestrel" on its own keeps the offer (m8).** It sets `Offer.named`; Kestrel does not say "Yes?", and the bar says
  "Yes? Say 'yes' or tap Ask." (`OfferBar.NAMED`). The next utterance that starts before the deadline is read as after
  the name (`OfferRules.readsAfterName`): "yes" or "ask" accepts, "no" dismisses, anything else is a named command that
  ends the offer. One that starts once the offer is over is read without the name.
- **An unknown focus hides the heard words (m3).** The bar shows `ListeningTexts.FOCUS_UNKNOWN`, "Kestrel heard you. It
  hides the words while it cannot see the screen.", instead of the transcript.
- **The rules alone decide whether the offer stands (I2).** AppGraph sends every settled screen; the rules read the
  focus for it only while an offer stands. Listening reports `OfferEvent.Shown` when the card shows and
  `OfferEvent.Hidden` when the card or the bar's words cannot show or stop showing, and the rules end the offer then. The
  note "shown" comes from `OfferEvent.Shown` (`Offer.visible`), not from the show; an offer that never showed leaves no
  note; and only a visible offer takes a spoken answer.
- **Only an answer that started once the offer showed counts (m1):** `Offer.answeredBy(spokeAt)`, from `Offer.shownAt` to
  the deadline. An earlier one counts as it would without the offer.
- **At the deadline, the card and the bar's words go (m2).** The deadline's timer (`OfferEffect.TimeDeadline`) is armed
  once, at the show, and nothing re-arms it. When an utterance started in time (`Event.Speaking`, `Offer.answering`), the
  deadline hides the card and the bar (`OfferEffect.Hide`) but keeps the offer, and its own timer
  (`OfferEffect.TimeAnswer`, `answerMillis` from its start, `OfferEvent.AnswerEnded`) ends it as timed out unless its
  transcript came first.

**Changes of structure (I3, m7):**
- The offer's model, events and effects are in `Offer.kt`: `Offer`, `OfferNote`, `OfferBar`, `OfferExclusion`;
  `OfferEvent` (`Shown`, `Hidden`, `TimedOut`, `AnswerEnded`, `Answered`, `Touched`), `OfferPauseEnded`; and
  `OfferEffect` (`ShowCard`, `Hide`, which replaces `EndOffer`, `Note`, `TimeDeadline`, `TimeAnswer`, `TimePause`).
- `OfferRules` holds every rule of the offer: `heard` (was `Rules.whileOffering`), `accept`, `react` for the offer's
  events, `speaking`, `pauseEnded`, `keep` (no longer re-arms the timer), `end`, `exclusion` and `endIfExcluded`. It takes
  the idle routing and `converse` as functions; `Step.then` is a member of `Step`. Rules.kt went from 1728 to 1661 lines.
- Listening's presentation of the offer is `OfferDisplay` in `listen/` (the card, the bar's countdown, the notes and the
  reports to the rules), whose countdown is `BarCountdown`, which the follow-up window's "Go on…" shares; the offer's
  words come from `OfferTexts`, which `OwnerCard.offer` reads too, and `ListeningTexts.offer` and
  `OfferRules.secondsLeft` are gone (`BarCountdown.secondsLeft`). Listening.kt went from 1797 to 1722 lines. The general
  split of Rules.kt (State, Event, Effect and Feedback into files of their own) stays a follow-up task.

**Minors:** final LFs in `CorpusVerdict.kt`, `FocusReading.kt`, `InputFocus.kt` and `OrchestratorTest.kt`;
`scripts\voice-eval.ps1 -Show` prints ` offer=` for an offer line through `Format-EvalMiss` in `scripts\lib\Corpus.ps1`;
spec 22.7.3 names the conversation's answer rule (`AnswerWords`, as `VoiceAnswers`). The gate's device-test APKs
(19d429af) were measured (docs/building.md): 3 min 22 s against 2 min 51 s from a clean build without the build cache;
the convention plugin now builds them only for modules with device-test sources (`src/androidTest*`), which leaves out
`:core:perception`, `:core:screen` and `:testapp` (2 min 56 s). docs/building.md's release paragraph lists the build of
the device tests' APKs among CI's checks.

**Device tests (compiled; Task 11 runs them):** `AppCommandsTest#anUnnamedOpenWithATaskAfterTheAppsNameIsBareSpeech` now
checks that the second unnamed phrase leaves the first offer standing and runs no command;
`OfferCommandsTest#anAmbientPhraseAndAnUnnamedYesStartNothingAndTheOfferTimesOut` says the TV's talk between the phrase
and the "yes" and checks that the offer stands and no command ran. The device counts do not change.

**Counts:** `:app` JVM A₀ + 47 (+9: `OfferRulesTest` +5, two replaced and seven added, among them
`anUnnamedInstantCommandEndsTheOfferAndRuns`; `ListeningTest` +2, one replaced
and three added; `OrchestratorTest` +2); Pester P₀ + 2 (+1: `Corpus.Tests.ps1`'s case of `Format-EvalMiss`). The other
counts do not change.

## Self-review

- **Every requirement of sections 22.7.2 to 22.7.4 and D53 has a task:**
  - `TaskPhrase` with its two kinds, read by the open command's own rule, a short miss and every phrase without "open" or "launch" at its start excluded: Task 1.
  - The exclusions: a sensitive field of the three categories with or without the keyboard and dictation (`privateInput` widened, Tasks 2 and 3), dictation also in a phone number field (`InputFocus.dictating`), a text field with the keyboard, the strict bare label (the bare speech's own result, Task 4), a goal in any phase, an instant command or a question of Kestrel's or its own request, paused, a call, the screen off or locked, a blocked microphone, an agent-free app and Kestrel's own screen, the 10 s pause, and the switch: `OfferRules.exclusion` (Task 4), with `OfferRulesTest#everyExclusionAtTheRouteLeavesThePhraseBareSpeechWithoutAnOffer`.
  - The three checks: `startCommand`, `commandEnded` and `accept` (Task 4), with a test for each; the end at a change: `OfferRules.endIfExcluded` after every step and `Event.ScreenSettled`, `Event.AgentFree` and the mode, screen, call, microphone, goal, question and switch events (Tasks 4 and 6).
  - What the owner sees: the bar's text with its seconds and the card with Ask and Dismiss through `CardDesk`, with `filterTouchesWhenObscured` as every card has it; the private-input rule on both (Listening's countdown and `ShowOffer`); no speech (Tasks 4 and 5).
  - 8 s as a fixed constant from the moment that the offer showed: one deadline (`Offer.deadline`, on `EventReading.now`'s clock) that the timer, the bar's seconds and every answer read, which nothing moves; an answer that started before it may finish, and a transcript or a silence after it ends the offer as timed out (Task 4: `theOfferHasOneDeadlineEightSecondsAfterItShowed`, `anAnswerThatStartedInTimeMayFinishAndNothingMovesTheDeadline`, the Orchestrator's and Listening's tests; Task 9: the ambient command test and `OfferTest` assert the end within the deadline).
  - What accepts it: Ask, or "Kestrel, yes" or "Kestrel, ask" with polite words, the name read by the same `AnswerWords` as the conversation's answers; never an unnamed "yes", which says "Say 'Kestrel, yes' or tap Ask.", nor "Yes, Kestrel.", nor "Kestrel" and then "yes" (`kestrelAloneEndsTheOfferAndTheYesAfterItIsACommandOfItsOwn`); only the button while media or game audio plays (Tasks 4, 5 and 6).
  - What ends it: no, dismiss, cancel, stop; Dismiss; the timeout; a touch elsewhere (the card's own outside touch); an exclusion; another utterance, routed as without the offer; the screen off, a call, a blocked microphone (Tasks 4 and 5).
  - The acceptance as a spoken command whose request is the phrase, on the voice channel, so that the allowance, the spoken replies and the follow-up window are those of any spoken command (Task 4).
  - Nothing kept or sent before the acceptance, and the activity log's five notes without words (Tasks 4 and 5; `noTextFormShowsTheWords`, and the network log's check in Task 9).
  - The switch on "Listening and activation" (Task 7); the corpus's lines and their verdicts, reported apart from the instant commands' share (Task 8); the JVM, device and voice tests of section 22.7.4 (Tasks 1, 4, 8 and 9), and the existing device test whose phrase now gets an offer (`AppCommandsTest`, Task 9); the spec's sections 8.3, 9.5 and 12.1, checked, and 18.8's rows with the menu's entry moved to 8C (Task 10).
- **The device tests that the brief names:** the ambient phrase and "yes" with no request, conversation, record or allowance (`anAmbientPhraseAndAnUnnamedYesStartNothingAndTheOfferTimesOut`, and `OfferTest#anUnnamedPhraseAndAnUnnamedYesStartNothing` with the real engines); the password field with the focus and the keyboard hidden (`aSensitiveFieldWithTheFocusAndTheKeyboardHiddenGivesNoOffer`, also the card and data-sensitive fields); a field that turns sensitive while an offer waits (`aFieldThatBecomesAPasswordFieldOrGetsTheFocusEndsTheOfferAndItsWordsGo`); the network log empty before the yes (`theOwnersPhraseShowsTheBarAndTheCardWithoutARequestAndKestrelYesStartsAGoalWithIt`).
- **8G stands alone:** it needs plan 8.0 only, adds no database version, touches none of 8A to 8F's files but `CardDesk`'s card types and the listening page, and ends green on kestrel-api37 with the dry suite unchanged (Task 11). The conversation screen's menu is left to plan 8C, and Task 10 says so in 18.8's rows of 8C and 8G and in 22.7.1.
- **Names are consistent:** `Route`, `Route.Instant`, `TaskPhrase` with `Kind.APP_AND_TASK` and `Kind.NO_APP`; `InputFocus`, `EventReading`; `SensitiveInput`, `SensitiveKind`; `Offer`, `OfferNote`, `OfferBar`, `OfferExclusion`, `OfferRules`, `OfferAnswers`, `OfferAnswer`, `AnswerWords`; `Offer.deadline`, `EventReading.now`, `Feedback.Offer.millisLeft`, `OfferRules.secondsLeft`; `Work.OFFERING`; `Event.OfferTimedOut`, `OfferAnswered`, `OfferTouched`, `OfferPauseEnded`, `ScreenSettled`, `OtherAudio`, `AgentFree`; `Effect.ShowOffer`, `EndOffer`, `NoteOffer`, `TimeOffer`, `TimeOfferPause`; `Feedback.Offer`; `BarOwner.Offer`; `OfferCards`, `CardOffers`, `OwnCardKeys`; `CardChoice.Ask`, `Dismiss`, `Elsewhere`; `CardQuestion.outsideTouch`, `CardEnd.TouchedOutside`; `ScreenSession.settled`; `OtherAudioUsages`, `OtherAudioWatch`; `ListeningOptions.offerToAsk`; `FocusReading`.
- **No placeholder** is left but the values that only a run gives (the counts measured at the start, the mode and the accessibility setting of Task 11's Step 2), each named where it is read.
