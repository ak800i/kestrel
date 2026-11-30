# Building and releasing

## Building

Kestrel builds on Windows with PowerShell. You need:

- the JDK that comes with Android Studio, in `C:\Program Files\Android\Android Studio\jbr` (if it is not there, set `JAVA_HOME` to a JDK 21);
- the Android SDK with the packages `platforms;android-37.0`, `ndk;27.1.12297006` and `cmake;3.22.1` (for Kestrel's small native library in `:core:voice`), in the folder that `ANDROID_HOME` names (`D:\AndroidVMs\SDK` if the variable is not set).

```powershell
scripts\gradle.ps1 assembleDebug                    # build the app
scripts\gradle.ps1 check                            # unit tests, lint, the device tests' build and the privacy audit
scripts\gradle.ps1 :build-logic:convention:check    # tests of the audit itself
scripts\gradle.ps1 :repositories:check              # tests of the repositories plugin (build-logic\repositories)
```

`check` runs the privacy audit (`kestrelAudit`) for every build variant, so the debug build that the scripts install is audited too. It also builds the APK of every Android module's device tests (`androidTest`), so a change that breaks their compilation fails `check` and CI, although the device tests themselves run only through the scripts that the README names.

A release build (`scripts\gradle.ps1 :app:assembleRelease`) is signed only when the variables `KESTREL_KEYSTORE` (the keystore file), `KESTREL_KEYSTORE_PASSWORD`, `KESTREL_KEY_ALIAS` and `KESTREL_KEY_PASSWORD` name a key; otherwise Gradle writes `app-release-unsigned.apk` (design spec, section 17). `scripts\install.ps1 -Serial $serial -Release` sets them to this computer's debug key, builds the release APK and installs it over the debug build, which keeps Kestrel's data; the release build has no test hooks, so `scripts\install.ps1 -Serial $serial` puts the debug build back afterwards.

The first build downloads sherpa-onnx's Android library (39 MB), which contains the speech engines, from sherpa-onnx's GitHub release. Gradle checks its SHA-256 hash against `gradle/verification-metadata.xml`. The library contains its own copy of ONNX Runtime, so a new version of sherpa-onnx needs a new audit of that copy (`audit/rules.txt`) and a new hash.

`scripts\test-scripts.ps1` tests the PowerShell scripts with Pester in Windows PowerShell 5.1 and in PowerShell 7, and checks them with PSScriptAnalyzer; the comment at its top lists the modules that it needs.

Gradle and the Kotlin compiler keep running in the background between builds. During a build they use about 3 GB and 2 GB of memory. They stop by themselves 15 minutes after the last build, and `scripts\gradle.ps1 --stop` stops them at once. Gradle runs them on Java 21, as `gradle/gradle-daemon-jvm.properties` asks, so a Gradle that you start from another JDK, such as the one that `JAVA_HOME` names, uses the same processes as `scripts\gradle.ps1`, as long as Android Studio's JDK is the only Java 21 on the computer.

To open the project in Android Studio, use Android Studio Rabbit 2 (2026.2.2) or newer, which supports version 9.5 of the Android Gradle plugin.

## Releasing

A release is a tag `v<version>`, such as `v1.0.0`, whose version equals the app's `versionName` in `app/build.gradle.kts` (design spec, section 17). The workflow `.github/workflows/release.yml` runs for every pushed tag that starts with `v`: it checks the release's notes (below), runs CI's checks (the audit's own tests, the unit tests, lint and the privacy audit), decodes the release key from the repository's secrets into the runner's temporary folder, builds the signed release APK, refuses an APK whose version differs from the tag's, that carries a debug key, or whose only signer is not the release key (by its certificate's SHA-256 digest, which the workflow pins), and creates a GitHub release with `kestrel-<version>.apk` and `kestrel-<version>.apk.sha256`, whose text is the release's notes. A tag with a hyphen, such as `v1.0.0-rc.1`, makes a pre-release.

Each version's notes are `docs/release-notes/<version>.md`, which its pre-releases share: what the version brings, and a section `## Known gaps` with one line `- …` for each known gap of the release, or `- None known.`. Right after the checkout, before CI's checks and the release key, the workflow refuses a tag whose notes are missing or name no gap (`scripts\lib\ReleaseNotes.ps1`), and publishes the notes file that this check found; and `scripts\test-scripts.ps1` checks every notes file in that folder.

`scripts\upgrade-test.ps1 -From <the previous release's APK> -To <the new release's APK>` checks that an update keeps Kestrel's data: it makes the disposable AVD `kestrel-release-test` from kestrel-api37's system image, installs the old release-signed APK, makes data through Kestrel's screens (test mode switched, and a vLLM profile with a key against a stub model server on this computer, reached through `adb reverse`), installs the new APK over it, checks the data, including that the network log's entry is still the old release's and that the profile's key still reaches the stub, and then, whatever happened, stops the emulator with every process that it started and deletes the AVD; it ends with exit code 1 when a check or that cleanup failed. When a step of the test failed, it also leaves the last screen description that it read in `eval-results\upgrade-test-screen.xml`, so that a stop at a screen can be compared with the screen without a second reader of the screen during the run, which disturbs the test's own. Release-signed APKs go only there: kestrel-api37's debug build holds the owner's data, and Android installs an update only with the installed app's signer.

The release key is in the repository's four secrets: `KESTREL_KEYSTORE_BASE64` (the PKCS12 keystore in base64), `KESTREL_KEYSTORE_PASSWORD`, `KESTREL_KEY_ALIAS` and `KESTREL_KEY_PASSWORD`. Outside GitHub, it is only in `%LOCALAPPDATA%\Kestrel\release-key` on the owner's computer, with its password protected for his Windows account, and in his own backup; it is never committed. Without the same key, a later release cannot install over an earlier one.

Before a tag, follow the release checklist, [docs/release-checklist.md](release-checklist.md) (design spec, section 18.6). It names the command of each step and what "passes" means: the version first; CI on `main`; the release candidate on the test devices; the device tests, listening's start and memory checks and the dry suites on `kestrel-api37`; the task suite with `--compare` against its baseline and the multi-turn tasks live, on `kestrel-api37` and on the Galaxy A71 while it is connected; the injection suite; the egress lists; the voice evaluation; the release build on `kestrel-api37`; the devices put back; the release notes and their known gaps; the pre-release and the update from the previous release on a disposable AVD; and the tag with the check of the published release, its hash and its signer's digest.
