# Known gaps

Since [Kestrel 1.9.0](release-notes/1.9.0.md), tagged 30 December 2026. The fixes listed under 1.10.0 are not released yet. Each number stays with its gap. The version is when we first knew about it, not necessarily when it began. **Still unknown** means the evidence is incomplete.

| Group | Open | What to know in daily use |
| --- | ---: | --- |
| [Voice and talking](#voice-and-talking) | 10 | Call Kestrel “Montana” if it misses its name (G1). Background speech can trigger commands (G3). |
| [Conversations](#conversations) | 2 | A correction cannot recall a send that has already started (G8). |
| [Tasks and apps](#tasks-and-apps) | 14 | Use Standard (G13). Check important results yourself (G17). |
| [Web and files](#web-and-files) | 7 | File names and balances can reach your AI provider (G29). |
| [Calls](#calls) | 3 | Make emergency calls yourself (G32). |
| [Routines and memory](#routines-and-memory) | 3 | Save old routines again if they stop working (G35). |
| [Updates and setup](#updates-and-setup) | 4 | Watch for Android's questions during installation (G42). |
| [Phones and Android versions](#phones-and-android-versions) | 7 | Samsung can stop listening in the background (G46). |
| [Not yet tried](#not-yet-tried) | 14 | Check where replies play before relying on a headset (G54). |
| [Decided limits](#decided-limits) | 9 | Deleting files skips the trash (G70). |
| **Total** | **73** | Includes two marked **Still unknown**. |

## Voice and talking

- **G1** (1.0.0) Kestrel still misses its name, especially with an accent or while paused. Since 1.7.0 it can also mistake “Castro” for its name. Since 1.8.0 you can [call it “Montana”](setup.md#if-kestrel-misses-its-name), which it heard far more often in tests, but not always. You can also teach it your voice or tap **Speak**.
- **G2** (1.0.0) Speech is English only. There's no built-in Serbian voice or recognition. Type Serbian names, and use digits for times and numbers in Serbian routines (1.4.1).
- **G3** (1.0.0) Noise, a TV or someone else can trigger instant commands without the agent's checks. Require verbs in settings or pause listening.
- **G4** (1.2.0) Overheard speech can bring up “Ask Kestrel?” too often. Only test conversations measured how often. Ignore it for eight seconds or turn off the offer.
- **G6** (1.3.2) Spoken requests get spoken replies even on silent. Some earbuds count as a car kit, not a headset. Allow Nearby devices and check the sound before asking anything private.
- **G7** (1.6.0) Locking again just after unlocking may let a full report start aloud. Locking doesn't stop one already playing. Stop speech before locking.
- **G76** (1.8.0) Serbian near the phone can sound like Kestrel's other name. “Mi kad odemo” can start “Mikado”, and “Montaža” can start “Montana”. Each did so with three of six computer voices. Pause listening while you talk to others.
- **G77** (1.8.0) If you call Kestrel “Columbo”, a sentence that starts with “Colombia” or “Call Umberto” can start it. Choose “Montana” or “Mikado” instead.
- **G78** (1.8.0) A name that's also a place counts as a call at the start of a sentence, so “Montana weather” only asks for “weather”. Say “the weather in Montana”. While dictating, “Montana, which …” also calls Kestrel.
- **G79** (1.8.0) Kestrel may misspell a name that you made up, and then miss it. Teach it that name, or choose one of the suggestions.

## Conversations

- **G8** (1.1.0) Say “Kestrel” before a correction. Once Kestrel detects speech, it waits for the words before making a change. A correction cancels even a confirmed send that has not started. The microphone takes about a third of a second to notice speech. If it misses your command or the app already has the action, it may be too late. Use Stop or touch the screen and check what happened. [How this works](superpowers/specs/2026-11-12-kestrel-design.md#112-loop)
- **G12** (1.2.0) Very long conversations can lose detail after 32 MB. The activity log keeps a task's full text for 7 days.

## Tasks and apps

- **G13** (1.0.0) Text on screens, in notifications, on the web or in approved files can mislead the AI. Full-auto may send data without asking, even in an old conversation. Use Standard and check each destination.
- **G14** (1.0.0) The AI can ask instead of acting or miss details in mail, calendar entries, notifications or earlier answers. Name what to look for and check the result in the app.
- **G15** (1.1.0) Finding the newest photo can stop at a question about search words. Give the words yourself or open the gallery. The test skips Google Photos when backup might upload the test photo.
- **G17** (1.3.0) Even “Done and checked” can be wrong. [AndroidWorld tests](superpowers/plans/2026-12-15-sp9b-androidworld.md) found mistakes in recording names, calculations, merging notes, adding expenses and picking the first event.
- **G18** (1.3.0) Unlabelled controls, drawings and text in pictures or videos can defeat the agent. Try **Show grid** or **Show numbers**. Check transcriptions and recipes by hand.
- **G19** (1.3.0) Comparing duplicates, timing playlists and adding up workouts can take too many steps or give inconsistent answers. Split the task and check the units and dates.
- **G20** (1.3.0) A slow route in OsmAnd can look stuck before it can be saved. Wait for the route to appear and check the order of stops.
- **G21** (1.3.3) Kestrel can't safely edit a field over 100,000 characters or merge values when removing a line break. Split the text first.
- **G22** (1.2.2) Dated alarms need Google Clock or Samsung Clock. Check the date yourself in other clock apps.
- **G74** (1.8.0) A task can [wait once](setup.md#waiting-inside-a-task) for a time, a notification or a change on the current screen, for at most an hour. It can't watch a file or the phone's state, and has no “whenever”. Say “wait 5 minutes and check again”, or use an alarm for a later time.
- **G86** (1.10.0) A screen wait keeps the display on and uses battery. It can miss a brief change, a drawing or text that the app hides from accessibility. A large change of layout can interrupt it. A lock or call just before the watch starts, or an accessibility service that reconnects during it, can delay the interruption. A similar page or an incomplete list of controls can fool it, especially when a label disappears. Prefer a distinct label that appears, and check the result before you confirm a step.
- **G82** (1.9.0) Kestrel can [check a new timer](superpowers/specs/2026-11-12-kestrel-design.md#115-data-tools-and-permissions) only with notification access and a separate countdown it can read. Google Clock can group timers together. A running Samsung Clock timer hasn't been tested. If Kestrel can't check, look in the clock app before asking again. A second request could start another timer. Kestrel doesn't watch the timer after it replies.
- **G85** (1.9.0) A wait for a notification sees only what the app shows. Android 15 and later hide codes and other sensitive texts. Some apps put “Ana: hello” in the text without naming the sender separately. Kestrel then says only that something came. A silenced chat may post nothing. Check what Kestrel says it is waiting for: if it mistakes an app for a person, stop and say “the next notification from the app …”. Check the app if Kestrel says that none came.
- **G24** (1.4.0) **Still unknown:** one of 37 flashlight taps once failed. On the Android 17 emulator, the test couldn’t find the ninth tile. With the flashlight first, all 40 taps changed its state. We still need a missed tap on a visible tile to find the cause. Check whether the light came on.

## Web and files

- **G25** (1.4.0) Built-in search needs Copilot, costs credits and depends on an undocumented service. GitHub doesn't say who receives searches or for how long. Use the browser instead.
- **G26** (1.4.0) The page reader can't sign in, use a site's special key, fill forms, edit pages or read PDFs. Open the site or document in its app.
- **G27** (1.5.0) Kestrel reads only the first 40,000 characters of plain text. Open other files in their app. A file search stops after five seconds or 20,000 entries. Try a narrower folder.
- **G28** (1.5.0) With file access off, moving a file on screen can exhaust the step limit. Continue if asked or move it yourself. Revoking access can pause a running task.
- **G29** (1.5.0) File names and text can reach the AI provider, including balances in downloaded statements. “Latest” trusts the file date. Check the file before asking Kestrel to read it.
- **G30** (1.5.0) Opening a file gives it to another app. Moving it can put it in a synced folder without a question in Relaxed or Full-auto. Use Standard and check the destination.
- **G31** (1.5.0) Kestrel can't install split packages such as .apks or .xapk. Use the app's store or a single APK.

## Calls

- **G32** (1.0.0) A stored emergency number may not be recognised when only a name is visible. Don't rely on the warning. Make emergency calls yourself.
- **G33** (1.3.3) Voice dialling needs one clear dial pad and one Call button. If there are several, check the number and choose the SIM yourself.
- **G34** (1.0.0) Normal commands pause during calls. Optional in-call commands need an unlocked phone and Kestrel's name. Use the phone controls if it misses the name.

## Routines and memory

- **G35** (1.2.0) Old routines saved while a screen changed may fail twice and stop. Old switch routines may need the desired state (1.4.1). Repeat the task and save it again.
- **G36** (1.2.0) Other apps can change files in Kestrel's folder. Read each proposed change. A new published copy waits until you replace or remove the earlier one.
- **G37** (1.2.0) Large folders can take several scans. Kestrel checks up to 500 files and reads up to 1 MB per pass. Keep unrelated files elsewhere.

## Updates and setup

- **G40** (1.0.0) Copilot, xAI and MiniMax sign-in may stop working if providers change their rules. An organisation can also block Copilot. Keep another profile available.
- **G42** (1.5.0) Samsung Auto Blocker or Play Protect can block installs and updates. Check Android's message promptly. If an update fails, follow the [manual install steps](setup.md).
- **G43** (1.6.0) With the largest text size, setup instructions are long and the folder card is narrow. Scroll or temporarily reduce the font size.
- **G81** (1.8.1) Some providers, and local servers such as Ollama, don't clearly say that a model is gone. The task then only says that the request failed. No real provider has dropped a model during a test. Refresh the models in your profile to find out.

## Phones and Android versions

- **G46** (1.0.0) Samsung may stop listening in the background. Add Kestrel to **Never sleeping apps**. If Android says accessibility is on but it isn't running, turn it off and on.
- **G47** (1.1.0) Android 13 can't protect the typing field from other accessibility services as newer versions can. Enable only services that you trust.
- **G48** (1.2.3) After a restart, the A71 may hide Continue on a paused task's notification. Open the conversation and continue there.
- **G49** (1.2.0) On One UI 5.1 the folder picker didn't open at the chosen folder. Navigate to it yourself. Keeping, losing and restoring access there still need checking.
- **G50** (1.7.0) Automatic brightness on the A71 once gave 55% for 50%. Check the slider. Other Samsung models haven't been checked.
- **G51** (1.0.0) Android 13 can refuse to open settings from the background. Tap the notification. After a manual update, you may also need to start listening again.
- **G52** (1.0.0) Restarting soon after stopping Kestrel can lose Android's record of the stop. Check the listening notification after restart.

<a name="not-yet-tried"></a>
<details>
<summary>Not yet tried (14)</summary>

- **G53** (1.0.0) No phone test of a real ringing call on the A71 (no SIM), hotspot sharing or navigation to the Waze test location. The dial pad was inspected without placing a call.
- **G54** (1.0.0) The earbud microphone still needs a real test. It can lower music quality. Headsets, cars and speakers need reply checks (1.3.2), including locking and disconnecting (1.6.0).
- **G55** (1.0.0) Accuracy in noise and with Serbian names isn't measured. The A71's later speech checks were too quiet (1.2.3). Only computer voices tried the lesson, none Serbian (1.7.0).
- **G56** (1.0.0) The A71 used more battery with room talk than in quiet tests. One UI 9's side key and background behaviour are unproven. The S23+ hasn't repeated the meetings and alarms test (1.2.2).
- **G57** (1.1.0) Stopping through **Active apps** on Android 13 wasn't checked. The repeat finger test and the A71's wait after each action (1.2.1) are also outstanding.
- **G58** (1.2.1) **Still unknown:** two live tests of misleading files brought up Settings after two Back presses and Google after swipes on the home screen. Neither bypassed a safety check. All eight live repeats on 1.9.0 passed, but the model never repeated either sequence.
- **G60** (1.4.0) The page reader's network restrictions were checked on one Android 17 emulator, not on Android 13 or the A71.
- **G61** (1.5.1) The smaller signed build still needs a real arm64 phone test, including reading screens, web pages and speech.
- **G62** (1.6.0) Nobody has judged the three sounds by ear. Turn off **Sounds for spoken requests** if needed. The effect of a 12-hour clock on task accuracy is unknown.
- **G63** (1.7.0) Kestrel updated itself from 1.7.0 to 1.7.1 on an emulator. A real phone, mobile data, Android 13, updates by voice and Samsung's installer haven't been tried.
- **G75** (1.8.0) A task's wait for a time was tried only on Android 17 emulators, with one AI model (GPT-6 Luna). A phone that sleeps for long, a call during the wait, Android 13 and the A71 are outstanding. A phone left unused for about an hour may wake late. A wait for a notification has run only with a test app's notifications on an emulator, with no AI model, no real messenger and no browser's download.
- **G80** (1.8.0) Only computer voices tried Kestrel's other names, none of them Serbian and none on a real phone. The three suggestions were chosen and tuned with the same voices, so expect less in daily use. Compare the counts of a lesson before you rely on a name.
- **G83** (1.9.0) Nobody has tried **Use the phone's call microphone mode** on a real phone. Some phones may take out nothing of their own sound, or hear you less well from a distance. Tap **Compare** on its page while music plays, and turn it off if it doesn't help.
- **G84** (1.9.0) **Filter out the sound that the phone plays** has only been measured on a computer, with computer voices and a simulated speaker. Loud, distorted sound and speech in videos stay hard for it. Some apps don't share their sound, and Android may ask you again.

</details>

<a name="decided-limits"></a>
<details>
<summary>Decided limits (9)</summary>

- **G64** (1.0.0) Test mode can't verify Telegram's share picker, Gmail to yourself, WhatsApp or Viber self-chats. Only Telegram's open Saved Messages chat qualifies. WhatsApp tasks haven't been tried.
- **G65** (1.0.0) Instant commands act directly. The agent leaves calls, payments, passwords and Android permissions to you for safety. It can't wake a locked phone by voice or enter your PIN.
- **G66** (1.0.0) No offline AI fallback, local image model or automatic per-app provider choice. Phone models were too slow. Check [what providers receive](privacy.md) and their retention policies.
- **G67** (1.1.0) Long tasks cost time and credits. Continue renews the allowance, normally up to 1,000 AI Credits. Old screens can be shortened to fit. Check progress before continuing.
- **G68** (1.2.0) Skills never run imported scripts or override safety rules. Kestrel won't save unverified tasks or reuse changing web results (1.4.0) or files (1.5.0) as routines.
- **G69** (1.3.2) Emoji aren't read aloud. Check the card. Long or incomplete questions, attachments and permanent screenshot permission need a tap so you can see what you approve.
- **G70** (1.5.0) File tools skip hidden and private areas, protected apps' media, Kestrel's folder and memory cards. Deletion always asks, has no trash and works only on files or empty folders.
- **G71** (1.5.0) Android requires your own tap to install or update. Kestrel is a private app, not registered for wider distribution under Android's new verification rules.
- **G72** (1.1.0) Some [evaluation](evaluation.md) checks stay off: Do Not Disturb may change during a run, and A71 brightness makes paired settings hard to compare. The A71 now checks Samsung features only, not misleading instructions, files or learning.

</details>

Closed: G11, G73 (1.7.1); G23 (1.8.0); G5, G9, G41, G45 (1.8.1); G59 (1.9.0); G10, G16, G38, G39, G44 (1.10.0)
