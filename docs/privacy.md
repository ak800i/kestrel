# Privacy rules

These are Kestrel's privacy rules. [The README](../README.md#safe-and-private) gives them in brief.

- Nothing leaves the phone except the traffic to the LLM provider that the owner configures, and the download of the speech and OCR models: when the owner taps Download in the setup checklist, the phone asks the models' own hosts (GitHub, Hugging Face and ModelScope) for the files, so these hosts see the phone's address and which files it downloads, and nothing else. Speech recognition, voice output, OCR and all storage run on the phone, and there is no telemetry of any kind.
- All network traffic goes through one HTTP client with a host allowlist. The models' hosts are on it only for the model download, and the build-time audit allows only the hosts that `audit/rules.txt` names, each with a reason. Every request is written to an encrypted network log that the owner can view and delete.
- A build-time audit fails the build when a dependency is a known telemetry or advertising library, when a licence is not compatible with GPL-3.0, when code outside the network gateway uses network APIs, when a native library imports socket functions, or when a native library of a release build carries debug information or a path of the build machine.

The full design is in [docs/superpowers/specs/2026-11-12-kestrel-design.md](superpowers/specs/2026-11-12-kestrel-design.md). Its sections 12 (safety, redaction and test mode) and 13 (privacy and network) give these rules in detail.

Where you see and control what Kestrel keeps and sends:

- the activity log, the network log and *Delete history*: the pages **Activity log** and **Network log** in [Setting up Kestrel](setup.md#setting-up-kestrel);
- datamarking: the page **Advanced** in the same section;
- the screenshots that go to the model only after your yes, and the location: **Looking closer** and **Location** in the same section;
- the hosts that the model download reaches: step 2 of the same section;
- the providers' credentials and the hosts on the allowlist: [Providers](providers.md).
