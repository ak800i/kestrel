# Kestrel's documentation

[The README](../README.md) says what Kestrel is. These pages give the details.

For people who use Kestrel:

- [Known gaps](known-gaps.md): what doesn't work, what to try instead and what still needs a real phone test.
- [Installing and setting up Kestrel](setup.md): installing a release, the setup checklist, the pages of the settings app, and how listening starts and stops.
- [Instant commands](instant-commands.md): what you can say without Kestrel's name, to drive the screen, dictate and edit text, and drive the phone.
- [Providers](providers.md): the AI providers, how a profile signs in, and how Kestrel counts the cost.
- [Privacy rules](privacy.md): what leaves the phone, the network allowlist and the build-time audit.
- [Customizations](customizations.md): instructions, memory, skills and routines, the Customizations screen, Kestrel's folder and the learning loop.

For people who build and test Kestrel:

- [Building and releasing](building.md): what the build needs, the Gradle commands, and how a release is made.
- [Coding standards](../CODING_STANDARDS.md): the rules that a review of a change applies.
- [Release checklist](release-checklist.md): what must pass before a release's tag.
- [Testing on a device](testing.md): the device tests, the emulator `kestrel-api37`, the debug hooks and the spikes.
- [The agent's evaluation](evaluation.md): the task suite, its baseline, the injection fixtures and the egress check, and Samsung Clock's tasks on the Galaxy A71, which checks only what is specific to Samsung ([What the A71 checks](testing.md#what-the-a71-checks)).
- [The A71 sessions](a71-sessions.md): the sessions on the Galaxy A71 and their measurements, and [the A71 run: what you do](a71-owner-guide.md).
- [Release notes](release-notes/): what each release brings.
- [The design specification](superpowers/specs/2026-11-12-kestrel-design.md), and the [plans](superpowers/plans/) that built Kestrel.
