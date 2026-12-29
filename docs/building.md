# Building and releasing

## Building

Kestrel builds on Windows and Linux with PowerShell 7. You need:

- any Java 17 or newer, in `JAVA_HOME` or on `PATH`, to start Gradle, which builds on the build's own JDK and downloads it itself ([The JDK](#the-jdk));
- the Android SDK with `platforms;android-37.0`, `build-tools;36.0.0`, `ndk;27.1.12297006` and `cmake;3.22.1` (the last two for `:core:voice`), in `ANDROID_HOME` or, when absent, `ANDROID_SDK_ROOT`. If both variables are set they must name the same directory. Only Windows has the fallback `D:\AndroidVMs\SDK`.

`scripts/lib/Host.ps1` owns the discovery of the host and of the Android SDK. Explicit paths are checked and never silently replaced by Windows defaults. `scripts/gradle.ps1` selects `gradlew` on Linux and `gradlew.bat` on Windows, retaining the same repository, device-task and serial guards. In a Linux shell, use `pwsh -NoProfile -File ./scripts/gradle.ps1 check`; inside PowerShell use `./scripts/gradle.ps1 check`. Forward slashes work on both hosts.

CI and `.github/workflows/copilot-setup-steps.yml` share the setup actions under `.github/actions/`: the SDK packages, Gradle's download cache, PowerShell, and the script-test dependencies. They install no JDK: Gradle provisions the build's JDK there as everywhere. Cloud setup runs `:repositories:check` to fetch and exercise project dependencies even on a cache miss, then stops Gradle. Automatic cloud setup takes effect only after its workflow is merged to `main`; opening its PR does not configure other sessions.

```powershell
scripts\gradle.ps1 assembleDebug                    # build the app
scripts\gradle.ps1 check                            # unit tests, Android lint, ktlint, the device tests' build and the privacy audit
scripts\gradle.ps1 ktlintFormat                     # correct the Kotlin to Kestrel's style (below)
scripts\gradle.ps1 :build-logic:convention:check    # tests of the audit itself
scripts\gradle.ps1 :repositories:check              # tests of the repositories plugin (build-logic\repositories)
```

`check` runs the privacy audit (`kestrelAudit`) for every build variant, so the debug build that the scripts install is audited too. It also builds the APK of the device tests (`androidTest`) of every Android module that has such sources (`src/androidTest`, now `:app`, `:core:datatools`, `:core:privacy` and `:core:voice`), so a change that breaks their compilation fails `check` and CI, although the device tests themselves run only through the scripts that the README names; a module without device tests builds no empty APK. The same modules' device tests get `:devicetest`, whose listener `SyncAtRunStart` runs `sync` on the device before their first test, so that the APKs that Gradle installed for the run are on its disk ([Testing on a device](testing.md#the-emulator)). Measured on this computer (a 12-core Ryzen 9 3900X) with the gate `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit` after `clean` and without the build cache, as CI runs it, one run each, on 2026-12-01: 2 min 51 s and 3 min 8 s without the device tests' APKs, 3 min 22 s with the APKs of all seven Android modules (three of them empty), and 2 min 56 s and 3 min 5 s with the four modules' APKs alone. The APKs' tasks took about 2 minutes of work in all (120 s, of which 32 s were the three empty modules'), which the parallel workers spread, so on CI's runner, which has fewer cores, more of that time adds to the gate's.

A release build (`scripts\gradle.ps1 :app:assembleRelease`) is signed only when the variables `KESTREL_KEYSTORE` (the keystore file), `KESTREL_KEYSTORE_PASSWORD`, `KESTREL_KEY_ALIAS` and `KESTREL_KEY_PASSWORD` name a key; otherwise the names of its APKs end in `-unsigned.apk` (design spec, section 17). `scripts\install.ps1 -Serial $serial -Release` sets them to this computer's debug key, builds the release APKs and installs the universal one over the debug build, which keeps Kestrel's data; the release build has no test hooks, so `scripts\install.ps1 -Serial $serial` puts the debug build back afterwards.

The first build downloads sherpa-onnx's Android library (39 MB), which contains the speech engines, from sherpa-onnx's GitHub release. Gradle checks its SHA-256 hash against `gradle/verification-metadata.xml`. The library contains its own copy of ONNX Runtime, so a new version of sherpa-onnx needs a new audit of that copy (`audit/rules.txt`) and a new hash.

`scripts/test-scripts.ps1` runs Pester, PSScriptAnalyzer and the text-file check. Its default is both shells on Windows and PowerShell 7 on Linux; `-Shell powershell` is refused on Linux. CI runs the Pester tests in Windows PowerShell 5.1 and in PowerShell 7 on Windows, and in PowerShell 7 on Ubuntu, each split over parallel jobs ([the jobs of CI](#the-jobs-of-ci)). `scripts/lib/ScriptDependencies.psd1` pins Pester and PSScriptAnalyzer for the runner and setup action. Install those modules with `Install-Module -RequiredVersion <version> -Scope CurrentUser` (Pester also needs `-SkipPublisherCheck`). Linux additionally needs the .NET 8 SDK or newer and `tar`: the fake native programs build with `scripts/tests/FakeProgram.csproj`, while Windows keeps its .NET Framework compiler. The fakes use only generated fixture data and no device.

The tests that only Windows can run are skipped on Linux, not removed, and one rule owns the skip: `Get-WindowsNativeSkip -Reason <name>` in `scripts/tests/WindowsNative.ps1`, where `scripts/tests/WindowsNative.psd1` names each reason (`Wmi`, `Console`, `JobObject`), says why Windows only, and holds the number of tests that carry it in each test file, so that a run of some of the files checks its own. A test file reads the rule in a `BeforeDiscovery` block and splats it into its `Describe` or `It` (`@WindowsJobObject`); an inline `-Skip:` on the platform would be a second rule. Every run of `scripts/test-scripts.ps1` prints a summary that lists the skipped tests by reason and name, and appends it to the job summary of GitHub Actions. The gate fails when a reason's count differs from the reviewed one in the `.psd1` (so a growing list needs a reviewed change), when a test carries a reason that the file does not name, when a Windows host skips a Windows-native test, and when a non-Windows host skips a test by no Windows-native reason. Their portable decision, privacy, restore and argument tests run on both hosts. Device execution remains Windows-only pending a verified Linux lifecycle port ([testing](testing.md#linux-and-cloud-device-runs)).

Gradle and the Kotlin compiler keep running in the background between builds. During a build they use about 3 GB and 2 GB of memory. They stop by themselves 15 minutes after the last build, and `scripts\gradle.ps1 --stop` stops them at once. Gradle runs them on the build's JDK ([below](#the-jdk)), so a Gradle that you start from another JDK, such as the one that `JAVA_HOME` names, uses the same processes as `scripts\gradle.ps1`.

### The jobs of CI

A push runs the whole gate as 18 jobs side by side ([ci.yml](../.github/workflows/ci.yml)). GitHub runs at most 20 jobs of this account at once, so a run must stay under that, and two runs at once wait for each other.

- **The build, in five parts.** The first part, `gate`, is the whole Gradle gate without the tasks that the other parts run: the audit of the release (`release audit`), Android lint (`lint`) and the unit tests of the app (`app tests`) and of the other modules (`module tests`). So a check that a module gains later runs in the first part by itself. Each part uploads its Gradle profile as an artifact, which shows the time of each task.
- **The script tests, in three shards for each shell**: Windows PowerShell 5.1 and PowerShell 7 on Windows, and PowerShell 7 on Ubuntu. `scripts/test-scripts.ps1 -Shard <i>/<n>` runs only the Pester files of shard i of n. `scripts/tests/Shards.ps1` splits the files that exist, the slowest first, each to the shard with the least time so far, by the measured times in `scripts/tests/Shards.psd1`. So a new test file always runs in exactly one shard, and needs an entry there only when it takes 5 s or more.
- **PSScriptAnalyzer and the text-file check**, once, because they give the same result in every shell, and **the build's JDK**, once in each shell.

`scripts/tests/Workflows.Tests.ps1` checks that the parts together are the whole Gradle gate and that no shard is missing.

To repeat a shard locally, run `scripts/test-scripts.ps1 -Shell powershell -Shard 3/3`, for example. The runner logs the UTC start and end of discovery and execution for each file. A separate PowerShell 7 process limits each shard to 12 minutes by default (`-ShardTimeoutSeconds`). If time runs out, it prints the last file event, the process tree and the PowerShell stacks that it can read, without command arguments or source lines. It gives the diagnostics up to 15 seconds, then stops the tree and fails without retrying. The longer job limit in CI also covers checkout and setup.

The numbers come from CI's runs 52099746892, 52100789590 and 52101905723 of 27 December 2026, which took 7.3 to 8.2 minutes:

- A build part takes 90 to 160 s to set up, of which 60 to 80 s are Gradle's first configuration of the build. Gradle then takes 160 to 360 s, of which about 100 s compile the modules that nearly every part needs, so a further part would mostly repeat work. The same part differs by more than half between runs, by its runner: lint took 218, 248 and 359 s. The unit tests in one part took 315 s and were the longest part of the run, so they are two.
- A script job takes 20 to 45 s to set up. All files together take 480 s on Ubuntu and 610 to 700 s on Windows. Two shards on Windows would end after the build; three end after 4 to 5 minutes, before it, so a fourth saves nothing for the run.

When one shard takes much longer than the others, copy the files' times from the jobs' logs into `Shards.psd1`.

### The APKs

One build of the app makes its APKs, all with the same version code (`build-logic/convention/src/main/kotlin/dev/kestrel/build/KestrelApks.kt`, with the ABIs in `KestrelAbis.kt`):

- The universal APK, `app/build/outputs/apk/<debug or release>/app-universal-<debug or release>.apk`, holds the native libraries for arm64-v8a, which phones use, and for x86_64, which the emulator uses. It is the APK that the scripts install, that the device tests run and that the A71 gets. `Get-KestrelApk` in `scripts/lib/Repository.ps1` gives its path to the scripts.
- The release build also makes `app/build/outputs/apk/release/app-arm64-v8a-release.apk`, which holds only the arm64-v8a libraries and is about 60 MB smaller. The release publishes it for phones, where Kestrel's own update picks it (design spec, D57), and no script installs it. The debug build does not make it.

Kestrel builds no libraries for other ABIs, and the APKs leave out those that dependencies bring. The audit checks each APK: `kestrelCheckApkAbis<variant>` fails when a variant lacks one of its APKs or has another one, when an APK's `lib/` folders are not the ABIs that it should hold, or when two APKs have different version codes. The scan of the native libraries reads every APK too. The check for test hooks and for classes from debug source sets reads the release's merged manifest and its classes before R8 shrinks them, which are the same for every one of its APKs.

### Shrinking

R8 removes from the release build the code and the resources that nothing uses (`buildTypes.release` in `app/build.gradle.kts`). The debug build keeps everything. R8 neither renames nor optimizes (`-dontobfuscate` and `-dontoptimize` in `app/proguard-rules.pro`), so a stack trace names the source's own classes, methods, files and lines, and no mapping file is needed.

Sizes of release 1.4.1 in MB (millions of bytes), measured on 29 December 2026 before and after shrinking. The native libraries and the dex files are stored uncompressed, so they take the same room in the APK and on the phone:

| Part of the arm64-v8a APK | Before | After |
| --- | --- | --- |
| `libonnxruntime.so` (OCR) | 28.6 | 28.6 |
| `libsherpa-onnx-jni.so` (speech, with its own ONNX Runtime) | 24.2 | 24.2 |
| Other native libraries | 0.1 | 0.1 |
| Dex files | 39.1 | 13.8 |
| Resources | 0.7 | 0.3 |
| Assets and other files | 0.3 | 0.3 |
| **The APK** | **93.1** | **67.4** |

The universal APK went from 155.3 to 129.6 MB, and its code on kestrel-api37b, with Android's compiled files, from 157.2 to 130.6 MB. The app holds no Material icon set and no model, and the licence texts take less than 0.1 MB.

With optimization the APK would be 61.3 MB, 6.1 MB less. It stays off, because R8 then merges and inlines code and puts its map ID in the place of each source file's name, so that Kestrel's crash and error logs could be read only with the mapping file of that very build.

**Rules.** R8 cannot see a use through JNI or reflection. Such code needs a keep rule with its reason, in the `consumer-rules.pro` of the module that brings the library: `:core:voice` keeps sherpa-onnx's classes and `:core:perception` ONNX Runtime's, which their native code finds by name. Room, kotlinx.serialization, coroutines and AndroidX bring their own rules, and the build itself keeps the components of the manifest.

**The audit** reads the classes as they are before R8, so it also finds a debug class that R8 would remove, and it reads the native libraries in the finished APKs. The same sources give the same APK entries, which the release checklist's comparison needs.

**Two copies of ONNX Runtime.** sherpa-onnx also publishes a library that uses a shared `libonnxruntime.so`, which would save about 19 MB for each ABI. Kestrel cannot use it now: sherpa-onnx 1.13.8 asks for the symbol version `VERS_1.28.2`, and ONNX Runtime's own Android library, whose Java classes the OCR uses, for `VERS_1.28.0`, so neither loads with the other's copy. Maven Central has no 1.28.2 of that library, and the versions from 1.29 on have telemetry. Look at this again when both exist in one version without telemetry.

**Testing a change of the rules or of a library.** Unit tests and the ordinary device tests run code that is not shrunk. The update test (`scripts/upgrade-test.ps1`, below) runs the release build, but neither speech nor OCR. To run the device tests on shrunk code, give the debug build the release's settings and rules for the time of the test, without committing it, together with keep rules for what the tests themselves call (R8's `TraceReferences` writes them from the test APK).

### The JDK

Kestrel builds on one JDK in every environment, the owner's PC, Linux, CI and the cloud: the latest that the build supports (AGENTS.md). `gradle/gradle-daemon-jvm.properties` is its one definition: its Java version (`toolchainVersion`), its vendor, Eclipse Temurin (`toolchainVendor=ADOPTIUM`), and for each platform the address of one Temurin release (`toolchainUrl.<OS>.<ARCH>`). Gradle runs its daemon on that JDK, whichever Java started Gradle, and the whole build runs in the daemon or in processes that it starts on its own JDK, such as ktlint's, because no project names a Java toolchain of its own. Where Gradle has no Temurin of that version, it downloads the release from the file's address into `.gradle/jdks` in the user's home folder and uses it from there. It looks only at the JDK that started it, at `JAVA_HOME` and at the JDKs that it downloaded itself, because `gradle.properties` turns its search of the computer's other JDKs off (`org.gradle.java.installations.auto-detect=false`); a Temurin there whose version has the same major number is taken as it is, whatever its update. No script, workflow or setting chooses a JDK by the operating system or by `JAVA_HOME`.

The Java that starts Gradle, from `JAVA_HOME` or `PATH`, only runs Gradle's client: it reads the file, downloads the JDK when it is missing and starts the daemon. It needs Java 17 or newer, whatever its vendor.

The scripts' own Java tools run on the same JDK: `Use-KestrelJdk` (`scripts/lib/Repository.ps1`) asks Gradle for its home with the task `jdkHome`, without a daemon that would stay behind, and sets `JAVA_HOME` of the script's process to it, for `java` (`:tools:eval`), `keytool` and `jwebserver`, and for the Android SDK's `sdkmanager`, `avdmanager` and `apksigner`, which run on the JDK that `JAVA_HOME` names. It asks Gradle once in a process: the answer stays in the process's environment (`KESTREL_BUILD_JDK`) with the SHA-256 of `gradle/gradle-daemon-jvm.properties`, and is used again while that file is unchanged and the folder still has `java`, so that a script that runs `:tools:eval` many times, such as a benchmark trial, does not wait each time for the room of a Gradle run beside the emulators. A script test fails when a script runs one of them without it (`Host.Tests.ps1`), and another when a workflow or setup action installs a JDK of its own (`Workflows.Tests.ps1`). CI's `scripts` jobs show the JDK that the scripts get on each runner and shell.

To move to another JDK, when Gradle, the Android Gradle plugin, Kotlin, ktlint and the other tools support it, run `scripts/gradle.ps1 updateDaemonJvm --jvm-version=<version>`, which writes the file anew: the settings plugin of build-logic/repositories asks Adoptium's API for the latest Temurin release of that version on each platform (`TemurinResolver`), and the platforms that Temurin has no release for are left out. Then run the gate and commit the file. `DaemonJvmTest` (`:repositories:check`) fails when the file names another vendor, no Temurin release for Linux or Windows on x86-64, or different releases for different platforms.

To open the project in Android Studio, use Android Studio Rabbit 2 (2026.2.2) or newer, which supports version 9.5 of the Android Gradle plugin.

### The Kotlin linter

ktlint checks the style of all of Kestrel's Kotlin, so that reviews need not (process rule 5). The convention plugins give every module the task `ktlintCheck`, which `check` runs, and `ktlintFormat`, which corrects the files in place and lists what it cannot correct. Both read every `.kt` and `.kts` file under the module's `src` folder, whatever its source set (`main`, `test`, `androidTest`, `testFixtures`, `debug`, `testDebug` and any other), and the module's build script. The root project lints its own `build.gradle.kts` and `settings.gradle.kts` and build-logic's Kotlin and build scripts, because build-logic cannot apply its own plugins; so `scripts\gradle.ps1 check` lints build-logic too, and `:build-logic:convention:check` does not. A failure lists each violation as `file:line:column: message (rule)`, and `build/reports/ktlint/ktlint.txt` of the module keeps the list. Run `scripts\gradle.ps1 ktlintFormat` (or `:<module>:ktlintFormat`) and check its changes before you commit them.

ktlint's version is pinned in `gradle/libs.versions.toml` (`ktlint`, now 1.8.0). Its tasks run `com.pinterest.ktlint:ktlint-cli` from Maven Central in a JVM of their own, so the Kotlin compiler inside ktlint never meets the build's; the settings plugin in build-logic/repositories asks Maven Central for it like any other group, and `gradle/verification-metadata.xml` trusts it as it trusts every artifact but sherpa-onnx's and ONNX Runtime's. ktlint is no runtime dependency of the app, so the dependency audit does not see it. build-logic's `KtlintTaskTest` runs the same version over files that follow Kestrel's style and over a badly formatted one, with the repository's `.editorconfig`.

The rules are in `.editorconfig`, which IntelliJ IDEA and Android Studio read too. They are IntelliJ IDEA's Kotlin style (`ktlint_code_style = intellij_idea`, the style that the code was written in; ktlint's own style, `ktlint_official`, found 37,000 violations, mostly of its layout of signatures and chains), with these settings and rules off, each because the code consistently does otherwise (counts of 2026-12-04, over the 1,637 Kotlin files):

- `max_line_length = off`: the code has no line length limit. 1,477 files have lines over 120 characters (17,941 lines, 2,505 of them over 150), mostly code with strings and named arguments; comments are wrapped by hand at about 120.
- `ij_kotlin_line_break_after_multiline_when_entry = false` (the rule `blank-line-between-when-conditions`): a `when` has no blank lines between its entries, also when one of them spans several lines (1,469 places in 197 files).
- `ktlint_function_naming_ignore_when_annotated_with = Composable`: composable functions are named like classes, as Compose names them (94 functions).
- `annotation` off: an enum entry's annotation stays on the entry's line, such as `@SerialName("read-only") READ_ONLY,` (36 entries, against 4 with the annotation on a line of its own), and a type's annotation stays before the type, such as `val role: @Serializable(with = ModelRoleWords::class) ModelRole?`.
- `argument-list-wrapping` off: a wrapped argument list puts several short arguments on each line, such as a set of package names or the steps of a test (1,203 places in 140 files).
- `class-signature` off: a class's supertypes stay on the line of its name, also when there are several (47 classes), and a long supertype call continues on the next line; the rule would wrap only some of them.
- `function-signature` off: without a line length limit the rule would join every expression body to its signature, while the code puts a long one on the next line (1,061 places in 542 files).
- `statement-wrapping` off: a short lambda or block holds several statements on one line, such as `{ seen += it; false }` or `buildJsonObject { put("a", 1); put("b", 2) }` (615 places in 83 files).

Every other rule of the style is on. The rule `wrapping` stays on although 75 files put the last argument's opening bracket on the call's line, as in `Harness(screen, listOf(` with `))` at the end: the code does both about equally often (140 such closing lines against 148 on lines of their own), and the rules of trailing commas need `wrapping`. The first run of ktlint corrected those files.

So reviews can skip what ktlint now checks, by the rules that run with these settings:

- indentation: 4 spaces, continuation indents, no tabs (`indent`);
- spaces: around operators, commas, colons, keywords, `::`, `.`, `?`, `..`, brackets, braces, parentheses, angle and square brackets, annotations, modifiers and function types, at the start of a function's body and in comments; no double spaces;
- blank lines and line ends: no trailing spaces, one final newline, no two blank lines in a row, no blank line before a closing brace, at the start of a function's body or inside a call chain, and a blank line between declarations next to a comment or an annotation;
- imports: lexicographic order with `java`, `javax`, `kotlin` and aliases at the end, and no wildcard imports (unused imports are not checked);
- trailing commas in multi-line parameter and argument lists, `when` entries, destructurings and collection literals;
- braces of multi-line `if`, `else` and loops, and parentheses where `&&` and `||` mix;
- line breaks: of a call's arguments when the last one opens a multi-line block (`wrapping`), of operators and chains (`.`, `?.` and `?:` at the start of a continued line, `&&` and `||` at the end of the line before), of conditions, parameter lists, properties, enum entries, comments and KDoc, and none after `else` or before `=`;
- redundant code: braces and `toString()` in string templates, semicolons, `: Unit`, empty class bodies and files, parentheses before a trailing lambda, and a block body that is one `return`, which becomes an expression body;
- names: of classes, functions (but composables), properties, backing properties, packages and enum entries, and of a file that holds one top-level class, which is named after it;
- the order of modifiers, and comments and KDoc only where they belong (not inside argument lists or type lists).

## Releasing

A release is a tag `v<version>`, such as `v1.0.0`, whose version equals the app's `versionName` in `app/build.gradle.kts` (design spec, section 17). The workflow `.github/workflows/release.yml` runs for every pushed tag that starts with `v`: it checks the release's notes (below), runs CI's checks (the audit's own tests, the unit tests, Android lint, ktlint, the build of the device tests' APKs and the privacy audit), decodes the release key from the repository's secrets into the runner's temporary folder, builds the two signed release APKs ([The APKs](#the-apks)) and runs the audit's ABI check on them, refuses an APK whose version differs from the tag's, that carries a debug key, or whose only signer is not the release key (by its certificate's SHA-256 digest in `app/release-signer.txt`, which the update test and the app itself read too), and creates a GitHub release with `kestrel-<version>.apk` (the universal APK), `kestrel-<version>-arm64-v8a.apk` and a `.sha256` file for each, whose text is the release's notes after a paragraph that says which APK to pick: the arm64-v8a one for a phone, and the universal one for anything else, such as the emulator, or when in doubt. A tag with a hyphen, such as `v1.0.0-rc.1`, makes a pre-release.

Each version and its pre-releases share `docs/release-notes/<version>.md`. Follow [step 13](release-checklist.md#13-release-notes) for the link to [known gaps](known-gaps.md) and the changes to mention. Before the build, the workflow checks the notes, link and gap numbers with `scripts\lib\ReleaseNotes.ps1`. It publishes the file that passed.

`scripts\upgrade-test.ps1 -From <the previous release's APK> -To <the new release's APK> -FixtureApp <the worktree's :testapp APK>` checks that an update keeps Kestrel's data: it makes the disposable AVD `kestrel-release-test` from kestrel-api37's system image and with its memory and hardware keyboard, installs the old release-signed APK and the fixture app, makes data through Kestrel's screens (test mode switched, and a vLLM profile with a key against a stub model server on this computer, reached through `adb reverse`), installs the new APK over it, checks the data, including that the network log's entry is still the old release's and that the profile's key still reaches the stub, and then, whatever happened, stops the emulator with every process that it started and deletes the AVD; it ends with exit code 1 when a check or that cleanup failed. From a 1.1.x release to 1.2.0 or later, the stub is also a scripted chat model, with which the old release's agent earns route notes and a routine in the fixture app, beside an alias and a long fact on the old Memory page; the test then checks that the new release's first start converted them into its store of customizations, once, that they work before any folder is chosen and that they stay private; from a 1.2.x release to a later one, the old release's agent earns a route line, which the test accepts on the Review tab, and a routine, which "Save that as" saves, beside a memory file that the test types in Kestrel's editor, and the test checks that the new release converted nothing and that they still work ([the release checklist](release-checklist.md), step 14). When a step of the test failed, it also leaves the last screen description that it read in `eval-results\upgrade-test-screen.xml`, so that a stop at a screen can be compared with the screen without a second reader of the screen during the run, which disturbs the test's own. Release-signed APKs go only there: kestrel-api37's debug build holds the owner's data, and Android installs an update only with the installed app's signer. Before the release candidate exists, `scripts\upgrade-rehearsal.ps1 -Previous <the previous version>` makes a rehearsal's APKs, the published previous release and the worktree's release build both signed with this computer's debug key, and prints the test's command with `-Signer Debug`.

The release key is in the repository's four secrets: `KESTREL_KEYSTORE_BASE64` (the PKCS12 keystore in base64), `KESTREL_KEYSTORE_PASSWORD`, `KESTREL_KEY_ALIAS` and `KESTREL_KEY_PASSWORD`. Outside GitHub, it is only in `%LOCALAPPDATA%\Kestrel\release-key` on the owner's computer, with its password protected for his Windows account, and in his own backup; it is never committed. Without the same key, a later release cannot install over an earlier one.

Before a tag, follow the [release checklist](release-checklist.md) (design spec, section 18.6). It gives the commands and pass criteria from the version change through the check of the published release, its hash and its signer's digest.
