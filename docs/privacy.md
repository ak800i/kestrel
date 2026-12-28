# Privacy rules

These are Kestrel's privacy rules. [The README](../README.md#safe-and-private) gives them in brief.

- Nothing leaves the phone except the traffic to the LLM provider that the owner configures, and the download of the speech and OCR models: when the owner taps Download in the setup checklist, the phone asks the models' own hosts (GitHub, Hugging Face and ModelScope) for the files, so these hosts see the phone's address and which files it downloads, and nothing else. Only if you set Network access to Full (it is Restricted by default) does Kestrel also read web pages for a task: each site sees the phone's address and the address that Kestrel asks for. Speech recognition, voice output, OCR and all storage run on the phone, and there is no telemetry of any kind.
- A web search with a Copilot profile sends the search words to Copilot, the LLM provider that you configured, in a model request. A task searches only while you have set Network access to Full. GitHub does not document the tool, so Kestrel cannot tell you which search service gets the words from GitHub or how long it keeps them. The words never go into the network log, which shows only the request's host and path.
- All network traffic goes through one HTTP client with a host allowlist. The models' hosts are on it only for the model download, and the build-time audit allows only the hosts that `audit/rules.txt` names, each with a reason. Every request is written to an encrypted network log that the owner can view and delete.
- A build-time audit fails the build when a dependency is a known telemetry or advertising library, when a licence is not compatible with GPL-3.0, when code outside the network gateway uses network APIs or a WebView, when a native library imports socket functions, or when a native library of a release build carries debug information or a path of the build machine.
- A web page whose text only its scripts write is rendered in a hidden WebView, in a process that Android keeps off the network. Whatever the page asks for goes through the one HTTP client and into the network log, and its cookies and storage are gone before the next page. A release build whose manifest gives that process the network fails the audit.
- Kestrel keeps your customizations (instructions, memory, skills and routines, [Customizations](customizations.md)) in its own encrypted store, under a key of their own. When you choose a folder for them (Customizations, "Choose a folder", or the setup checklist), Kestrel writes plain copies there of what you approved and did not keep private, which other apps that can read your files, a sync app and a computer over USB can read. One gate keeps every secret out of every plain copy, export and share: a file that holds what looks like a code, a card number or a token stays only in the encrypted store, also when you approve it. What came from 1.1.0, and every item that Kestrel made private, stays only in the store until you publish it with "Write to the folder…". Kestrel never writes over a file in the folder, and never deletes one of your files: the only file it deletes there is the small test file that it writes and removes when you choose the folder. Every file that it did not write itself waits for your approval before it is used. Kestrel never asks for access to all your files.
- A customization never gives the agent any power. Approval only lets a file's text reach the model: the modes, the questions before a send, a share or a delete, the hand-overs, the agent-free apps, the link rules and test mode stay in Kestrel's code, a file's words never count as your words for what a task may do, and Kestrel's own app, where you review and approve, is agent-free. These are the threats that Kestrel guards against:

  | Who or what | What it could do | What stops it |
  |---|---|---|
  | Another app, a sync app or a computer | Add or change files in Kestrel's folder | Every file and change that Kestrel did not write waits for your review; tasks read only the store; Kestrel never writes over or deletes a file there |
  | A poisoned import or shared skill | Carry instructions for the model, such as "send the last code to …" | It waits, encrypted, for your review, with what Kestrel noticed in it; approval grants no power |
  | An approved file that turns out hostile | Tell the model to send, call, delete, pay, type a password, approve files or turn off test mode | The rules above stay in code; Kestrel's app is agent-free |
  | The agent itself | Propose memory, or edit the folder through a file manager | A proposal needs your yes; a change through another app waits for your review; the agent has no tool that writes the store or the folder |
  | A file that imitates Kestrel's own lines | Pretend to be your task or Kestrel's text | Every line of a file enters the prompt indented under its header, so it can never start a line of Kestrel's own |
  | Whoever reads the folder or an export | Read your customizations | Secrets never reach a plain copy; private items stay encrypted |

The full design is in [docs/superpowers/specs/2026-11-12-kestrel-design.md](superpowers/specs/2026-11-12-kestrel-design.md). Its sections 12 (safety, redaction and test mode) and 13 (privacy and network) give these rules in detail.

Where you see and control what Kestrel keeps and sends:

- the activity log, the network log and *Delete history*: the pages **Activity log** and **Network log** in [Setting up Kestrel](setup.md#setting-up-kestrel);
- datamarking: the page **Advanced** in the same section;
- the web pages that a task reads: the page **Network access** in the same section;
- the screenshots that go to the model only after your yes, and the location: **Looking closer** and **Location** in the same section;
- the hosts that the model download reaches: step 2 of the same section;
- the providers' credentials and the hosts on the allowlist: [Providers](providers.md);
- the folder of your customizations, what waits for your review, and *Delete all customizations*: the conversation screen's menu, **Customizations**.
