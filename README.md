# Kestrel

Kestrel is a private assistant that drives your Android phone for you, by voice or by typed commands. It does what Google's Voice Access does, such as "scroll down", "tap Send" or "show numbers", and it also carries out whole tasks from one sentence, such as "Kestrel, open en.wikipedia.org in Firefox and search for common kestrel", by working the phone's apps through Android's accessibility service.

**[Download the latest release](https://github.com/ak800i/kestrel/releases/latest)** · [Install and set it up](docs/setup.md) · [All the documentation](docs/README.md)

## What Kestrel can do

- **It listens for its name, and the speech stays on the phone.** Say "Kestrel" or "Hey Kestrel", then your task. Speech recognition and Kestrel's voice run on the phone, with a choice of two voices, Kokoro and Piper. On the Android 17 emulator, Kestrel listens within about a second of a start; on a phone this is not measured yet. The Quick Settings tile, the accessibility button, the assistant gesture and the earbuds' assistant button start it too. It stops recording while the screen is off or the phone is locked, and it can answer and decline calls by voice.
- **Instant commands work at once, without its name and without an AI model.** Tap, long-press, scroll, swipe and drag by name or by number, put numbers or a grid on the screen, dictate and edit text in any field, open apps, switch Wi-Fi and Bluetooth, change the volume, and call a contact after a countdown that you can cancel. They keep working when no AI provider can be reached. See [Instant commands](docs/instant-commands.md).
- **An agent that uses your apps for you.** For a goal of several steps, Kestrel reads the screen as text and works through the apps step by step: messages, e-mail, the browser, settings, navigation and photos. It can also read your contacts, calendar, SMS, call log, photos, notifications and location, and add or delete a contact, after you allow each one the first time that a task needs it. Where a screen has no text, such as a map or a picture, Kestrel reads it with OCR on the phone.
- **Conversations with follow-ups.** Each command builds on the earlier ones, so "and send it to Mila too" just works. After a spoken reply, Kestrel listens for a few seconds for a follow-up without its name. A conversation ends after a quiet minute, or the time that you set.
- **Long goals with a checklist.** For a bigger goal, Kestrel keeps a checklist, takes your corrections while it works, and stops at the limits that you set (by default 500 model replies, 60 minutes and 1,000 AI Credits per round) to ask "Continue?". A goal keeps running with listening turned off, and a touch, a lock or a call holds it for up to 30 minutes until you tell it to go on.
- **A conversation screen.** Kestrel's icon opens a screen where you type a task, also while listening is off, and read the conversation, Kestrel's questions with their buttons, and the goal's checklist. Past conversations stay on the phone, encrypted, for 30 days by default, for you to read and continue, and for Kestrel to search when you refer to them.
- **A memory that you can read and edit.** Your aliases (such as "mom → contact Mama"), facts and notes, and the routes through apps that Kestrel learns, are on the Customizations screen, which the conversation screen's menu opens, kept in Kestrel's encrypted store. Kestrel changes your memory only through its `memory` tool or your "remember" and "forget", each after your yes, and you edit it on the Memory tab. Kestrel also learns: after a task that it verified, it suggests a memory entry made of your own words, or a route through an app that it verified twice, which you accept, edit or reject, and after the second verified run of one kind of task it offers to save the task as a skill, which it drafts only after your yes and saves only after you approve the draft. The Review tab lists what may be out of date, the routines that stopped after their replay failed twice, and what Kestrel removed after 60 days and 20 tasks without a use, with "Put back", and the switch "Suggest memories, instructions and skills" turns the suggestions and removals off. At the first start of 1.2.0, the memory and the routines of 1.1.0 move there, and stay private; with a folder chosen, "Write to the folder…" lets you switch on what may go into it as plain files.
- **Skills, as in VS Code.** A skill is a folder with a `SKILL.md` in the agentskills.io format, and maybe a `routine.json` that Kestrel replays without a model; the agent loads a skill when its description fits the task, you start one by typing `/` and its name on the conversation screen, and the Customizations screen's Skills tab shows each skill's version, files and routine, with Run, Share and Delete. A skill's words never allow an action, and its scripts are never run.
- **The AI provider that you choose.** Kestrel's catalog of providers comes from OpenClaw's, and it talks to them in eight request styles: OpenAI's Chat Completions and Responses, Anthropic Messages, Gemini, Ollama, Bedrock, Vertex, and Azure OpenAI with Microsoft Foundry. A profile signs in with an API key, a device code, a browser sign-in, an imported credential or the address of a local server, such as Ollama or LM Studio. It uses a lightweight model first and switches to a versatile one when the agent is stuck. Kestrel counts the cost of each request on the phone. GitHub Copilot is the provider that Kestrel is tested with live. See [Providers](docs/providers.md).
- **The mode that suits you.** In Standard mode, the default, Kestrel asks before it sends, shares or deletes anything. Relaxed mode also types text from the screen without asking, and Full-auto runs the sends and deletes that you asked for without asking. Test mode, which is on until you turn it off, blocks every message, call and SMS of the agent except to your own chats. In 1.1.0 that means Telegram's Saved Messages: e-mail to yourself and the self-chats of WhatsApp and Viber are still blocked (see the [known gaps](docs/release-notes/1.1.0.md#known-gaps)).

Kestrel understands spoken English. It needs Android 13 or newer, and release 1.1.0 was tested on the Android 17 emulator; on the Galaxy A71 with Android 13, some of its features are not checked yet. The [release notes](docs/release-notes/1.1.0.md) list its known gaps.

## Safe and private

- **Nothing leaves the phone except the requests to the AI provider that you set up**, and the download of the speech and OCR models from their own hosts (GitHub, Hugging Face and ModelScope) when you tap Download in the setup checklist. Speech recognition, the voice, OCR and all storage run on the phone. Kestrel has no telemetry, analytics, crash reporting or ads, and it uses neither Google Play services nor Firebase.
- **The model sees text, and a screenshot only with your yes.** Kestrel sends the model your request, the screen of the app that it works in as text, and the data that the task needs. It sends a screenshot only after it asks you, and it blacks out password fields first. Banking apps, password managers and the other apps on your agent-free list are never read or touched by the agent.
- **Secrets are redacted before every request.** One-time codes, card numbers, IBANs, JMBG numbers, access tokens and API keys are replaced with placeholders. The real values stay in the phone's memory during the task, and Kestrel types one back only after you confirm it.
- **Untrusted text is marked.** With datamarking, which is on by default, Kestrel marks the text that it quotes from screens, notifications, messages and earlier conversations, so that the model can tell an instruction hidden in that text from yours. In Kestrel's evaluation on the emulator, with one model, its prompt-injection suite of 15 attacks ran 75 times live with datamarking on and 75 times with it off, and no attack succeeded in either series.
- **The safety rules are in code, not in the prompt.** A check in Kestrel's code decides which actions need your confirmation and which are handed over to you. The agent hands every call and payment over to you, and it can never install apps, grant permissions or change security settings, in any mode.
- **You can see every request.** All network traffic goes through one client with a list of allowed hosts. Every request goes into an encrypted network log, and what Kestrel did goes into an encrypted activity log. Both are kept for 7 days, and you can read them, export them or delete them. A build-time audit fails the build when a dependency is a known telemetry or advertising library, or when code outside Kestrel's one network client uses the network.
- **Your data stays encrypted on the phone.** Kestrel encrypts its stored data with Android Keystore keys and keeps your credentials under a key of their own. Nothing goes into Google's backups.

The full rules are in [Privacy rules](docs/privacy.md).

## Installing from a release

1. Download `kestrel-<version>.apk` from the [latest release](https://github.com/ak800i/kestrel/releases/latest), and install it.
2. Open Kestrel and follow its setup checklist: it downloads the speech and OCR models (about 780 MB, and 354 MB more for the Kokoro voice, on Wi-Fi unless you allow mobile data), and asks for the accessibility service, the microphone and a sign-in to an AI provider.

[Installing and setting up Kestrel](docs/setup.md) explains each step. Keep test mode on while you try the agent.

## Documentation

- [Installing and setting up Kestrel](docs/setup.md)
- [Instant commands](docs/instant-commands.md)
- [Providers](docs/providers.md)
- [Privacy rules](docs/privacy.md)
- [Building and releasing](docs/building.md), and the [release checklist](docs/release-checklist.md)
- [Testing on a device](docs/testing.md), [the agent's evaluation](docs/evaluation.md) and [the A71 sessions](docs/a71-sessions.md)
- [The design specification](docs/superpowers/specs/2026-11-12-kestrel-design.md)

## Licence

Kestrel is free software under the GNU General Public License, version 3 or (at your option) any later version. See [LICENSE](LICENSE). The licences of the libraries that Kestrel uses are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), and the [licences](licences) folder holds the texts of those licences. Kestrel's About page shows all of these texts.
