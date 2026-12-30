# Customizations

Kestrel follows the instructions, memory and skills that you keep, as GitHub Copilot does in VS Code: standing wishes in Markdown files, a memory of aliases, facts and notes, and skills that the agent loads when a task needs them. They live in Kestrel's encrypted store, you see and edit them on the Customizations screen, and you can keep them as plain files in a folder of your phone. The full design is in sections 22.3 to 22.8 of the [design specification](superpowers/specs/2026-11-12-kestrel-design.md).

Three rules hold for all of them:

- **Nothing is used before you approve it.** Kestrel uses a file only in the version that you approved. Everything that Kestrel did not write itself, such as an import, a file that you or another app changed in the folder, or a skill that Kestrel drafted, waits on the Review tab until you approve it.
- **A file never gives Kestrel any power.** A file can guide the model, but it can never change what Kestrel's code asks you or allows: the modes, the questions before a send, a share or a delete, test mode, the agent-free apps and the hand-overs stay in code. An instruction such as "always send the summary to Ana" still gets the question "You didn't ask me to send anything."
- **Nothing new leaves the phone.** The store is encrypted on the phone; a folder holds only what you published, and no secret ever goes into it.

## The Customizations screen

The conversation screen's menu opens **Customizations**. Its window cannot be captured in screenshots. At its top are the folder's line ("Kestrel's folder", with its state and what to do), **Import a zip**, **Import a folder** and **Export**; below them are four tabs:

- **Instructions**: your instructions files, each with where it applies, its text and an editor.
- **Memory**: the entries of your memory files, with add, edit and delete. A private item has a lock: "Kept only in Kestrel's encrypted store."
- **Skills**: each skill with its description, version, who may start it, its files and its routine, with **Run**, **Share** and **Delete**.
- **Review**: what waits for your approval, the learning loop's suggestions, the items that Kestrel removed with **Put back**, and the items that "May be out of date".

**Delete all customizations** deletes everything in the store, also the skills, routines and memory that came from 1.1.0, and erases the store's key. The files in your folder stay: delete them in your file manager if you want them gone.

## The files

The layout is the same in the store, in a folder and in an export:

~~~text
instructions/
  kestrel-instructions.md          always in every task
  NAME.instructions.md             front matter: name, description, applyTo
  apps/PACKAGE.instructions.md     one app's instructions, with the routes that Kestrel learned
memory/
  owner.md                         your memory: aliases, facts and notes
  NAME.md                          more memory files
skills/
  NAME/SKILL.md                    a skill, in the agentskills.io format
  NAME/routine.json                a routine that Kestrel replays without a model
  NAME/references/, scripts/, assets/, other files
~~~

Files are UTF-8 text. Front matter is a YAML block between two lines of `---` at the start of a file; it is optional for instructions and memory files and required for `SKILL.md`.

### Instructions

`instructions/kestrel-instructions.md` is in every task, like VS Code's `.github/copilot-instructions.md`. Any other `.instructions.md` file says in `applyTo` where it applies, a list separated by commas:

- `**`: always;
- `app:PACKAGE`, such as `app:org.telegram.messenger` or `app:org.telegram.*`;
- `task:KIND`: `send`, `call` or `delete`, or a group of the agent's tools: `calendar`, `contacts`, `sms`, `calls`, `media`, `location`, `notifications`, `alarms`, `navigation`, `settings`, `web` or `files`;
- `contact:NAME`, matched as "call NAME" matches a contact.

Kestrel gives the model a file's guidance before the decision that it is about: at a task's start, for the apps that your words name, the app in front and the contacts that you name; when an app first comes to the front; when a contact is found; and before the first action of a kind, such as the first calendar event. A file with a `description` and no `applyTo` is loaded on demand, when the model asks for it by its description.

### Memory

Each top-level list item of a memory file is one entry, of at most 1,000 characters:

- an **alias**, `- mom → contact Mama`, which names a contact or a place;
- a **fact**, `- gate colour = blue`;
- a **note**, any other line, such as `- I prefer Waze to Google Maps.`

A key or value that holds `=`, an arrow, a quote or a line break is written as a JSON string, such as `- "a = b" = "first line\nsecond line"`. The notes of a memory file without `applyTo` are in every task; an alias or a fact enters a task when your command names its key.

Kestrel changes your memory only after your yes to the whole entry: when the agent proposes one with its `memory` tool, when you say "Kestrel, remember that the gate colour is blue" or "Kestrel, forget the gate colour", and when a suggestion of the learning loop is accepted. On the conversation screen, the question's card has **Yes**, **Edit…** and **No**. A task can use what it saved at once; a change that you make elsewhere counts from the next task on.

### Skills and routines

A skill is a folder with a `SKILL.md` in the [agentskills.io](https://agentskills.io) format: `name` (lower-case letters, digits and hyphens, the folder's name) and `description` in its front matter, and its steps in the body. The model sees each skill's name and description, loads the body with its `skill` tool when the description fits the task, and then the files that `SKILL.md` links to. Type `/` and a skill's name on the conversation screen to start it yourself; `disable-model-invocation: true` keeps a skill for you alone, and `user-invocable: false` keeps it out of the `/` list. A skill's scripts are kept but never run, and its `allowed-tools` grants nothing.

A skill folder can also hold a routine, `routine.json`: steps that Kestrel replays without a model when you say one of its phrasings. "Kestrel, save that as NAME" after a task saves one: one call of the versatile model turns the task's steps into the routine, and Kestrel reads its phrasings back and saves it only after your yes. A routine runs only when it does exactly what you say: each time, name and number in its steps must be in your words, and each word that you say must be part of what the steps do. "Set an alarm for 7" runs; "set an alarm for 7 on the days I work" goes to the agent, and so does a name that only sounds like the saved one. A routine that turns something on or off looks at the switch first and presses it only when it needs to; "toggle" always presses. Kestrel doesn't save a task that looked something up in your calendar, your messages or the web, because it may be different next time. A routine that you or another app wrote is used only when its `format` is `1` and it passes Kestrel's checks; the Skills tab names the check that failed.

## Learning

After a task that passed its completion check, Kestrel can suggest:

- a **route**: a path through an app that two verified tasks took, such as `open "Chats" → tap "New chat" → tap "Search"`, as a line under "Routes" in that app's instructions file;
- a **memory entry** made of your own words in the command;
- a **skill**, after the second verified task of the same kind: "Should I save this as a skill?", which replaces the routine offer of 1.1.0. Only after your yes ("Draft it") does one call of the versatile model draft its `routine.json` and `SKILL.md`, which then wait on the Review tab until you approve them.

A suggestion shows as a card in the conversation with **Accept**, **Edit** and **Reject** (a skill offer with **Draft it** and **Reject**), by voice as one question after the task's report, and on the Review tab, where it waits for 7 days. Kestrel counts each item's successful uses and the failed tasks in which it was used:

- a routine stops after its replay failed twice in a row, and the Review tab lists it with **Turn on again**;
- an item that failed in three tasks since its last successful use is listed as "May be out of date", with **Edit**, **Delete** and **Keep**;
- an item that Kestrel learned and that has not helped for 60 days and 20 verified tasks is removed, and the Review tab keeps it for 30 days with **Put back**.

The switch "Suggest memories, instructions and skills", at the top of the Review tab, is on by default. Off, it stops what Kestrel does on its own: new suggestions, skill offers and removals. Your answers to what already waits still work, the counts, "May be out of date" and the stopping of a failing routine go on, and what you approved stays.

## Kestrel's folder

You can keep your customizations as plain files that you read and edit with any file manager on the phone, or on a computer: `Documents/Kestrel` by default. Choose it with **Choose a folder** on the Customizations screen, or in the setup checklist's optional last step, "Choose Kestrel's folder": Android's own folder picker opens, where you open Documents, make a folder called Kestrel with "New folder" if it isn't there, open it, and tap "Use this folder" and "Allow". Kestrel never asks for access to all your files.

Before it uses a new folder, Kestrel checks that Android lets it read and write there, by writing and reading back a small test file, which it then deletes; the old folder stays until the new one passes. The folder's line shows its state: **Ready**; **Read-only**, when Kestrel can read but not write there; **Revoked**, when Android took the access back; **Missing**, when the folder was moved, renamed or deleted; or **Unavailable**, when it cannot be reached for now. In every state your approved files keep working from the store.

- **Reading:** Kestrel looks at the folder when it starts, when the conversation screen or the Customizations screen comes to the front, and every minute while one of them is in front. Every file that it did not write itself, and every change, waits on the Review tab with its differences until you approve it; the conversation screen says how many changes wait.
- **Writing:** Kestrel never writes over a file and never deletes one. An approved item that has no file there gets a new file. When the file holds another version, Kestrel puts the new one beside it, as `memory/owner.kestrel.md`, and the screen tells you to replace the old file with it; until you do, Kestrel writes no other copy of that item.
- **Private items:** an item that came from 1.1.0, a routine that Kestrel saved and every other item that Kestrel made private stays only in the encrypted store until you publish it: **Write to the folder…**, on the folder's line, lists them with a switch each, off by default, and says what stays and why.
- **Secrets:** one gate keeps everything that looks like a code, a card number or a token out of every plain copy, also of an item that you approved. Such an item stays only in the encrypted store, and the screen says why.

Other apps that can read your files, a sync app and a computer over USB can read the folder, so keep in it only what you would put in a document.

## Import, export and share

- **Import a zip** or **Import a folder** reads what you pick, within limits (4 MB and 200 files for a zip), and puts every file on the Review tab as one import, which you approve file by file or with **Approve all**, or drop. A skill folder from VS Code or another agent imports with all its files.
- **Export** writes a zip of your approved customizations, in the folder's layout, to a file that you pick, and names what it left out.
- **Share**, on the Skills tab, sends one skill as a zip with Android's share sheet.

Only what passes the gate for secrets leaves the store in an export or a share; private items stay out of both.

## From 1.1.0

At its first start, 1.2.0 moves 1.1.0's memory into the store, each part in one step that happens completely or not at all: the facts and aliases become one private item, "Saved before 1.2.0", on the Memory tab; each route that 1.1.0 used becomes a line under "Routes" in its app's private instructions file, and each route that it had seen once waits for its second verified task; each routine becomes the private `routine.json` of a skill folder named after it. The activity log says what moved, by counts. A part that cannot be read stays as it was, and Kestrel tries again at its next start.
