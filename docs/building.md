# Building and releasing

## Building

Kestrel builds on Windows with PowerShell. You need:

- the JDK that comes with Android Studio, in `C:\Program Files\Android\Android Studio\jbr` (if it is not there, set `JAVA_HOME` to a JDK 21);
- the Android SDK with the packages `platforms;android-37.0`, `ndk;27.1.12297006` and `cmake;3.22.1` (for Kestrel's small native library in `:core:voice`), in the folder that `ANDROID_HOME` names (`D:\AndroidVMs\SDK` if the variable is not set).

```powershell
scripts\gradle.ps1 assembleDebug                    # build the app
scripts\gradle.ps1 check                            # unit tests, Android lint, ktlint, the device tests' build and the privacy audit
scripts\gradle.ps1 ktlintFormat                     # correct the Kotlin to Kestrel's style (below)
scripts\gradle.ps1 :build-logic:convention:check    # tests of the audit itself
scripts\gradle.ps1 :repositories:check              # tests of the repositories plugin (build-logic\repositories)
```

`check` runs the privacy audit (`kestrelAudit`) for every build variant, so the debug build that the scripts install is audited too. It also builds the APK of the device tests (`androidTest`) of every Android module that has such sources (`src/androidTest`, now `:app`, `:core:datatools`, `:core:privacy` and `:core:voice`), so a change that breaks their compilation fails `check` and CI, although the device tests themselves run only through the scripts that the README names; a module without device tests builds no empty APK. The same modules' device tests get `:devicetest`, whose listener `SyncAtRunStart` runs `sync` on the device before their first test, so that the APKs that Gradle installed for the run are on its disk ([Testing on a device](testing.md#the-emulator)). Measured on this computer (a 12-core Ryzen 9 3900X) with the gate `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit` after `clean` and without the build cache, as CI runs it, one run each, on 2026-12-01: 2 min 51 s and 3 min 8 s without the device tests' APKs, 3 min 22 s with the APKs of all seven Android modules (three of them empty), and 2 min 56 s and 3 min 5 s with the four modules' APKs alone. The APKs' tasks took about 2 minutes of work in all (120 s, of which 32 s were the three empty modules'), which the parallel workers spread, so on CI's runner, which has fewer cores, more of that time adds to the gate's.

A release build (`scripts\gradle.ps1 :app:assembleRelease`) is signed only when the variables `KESTREL_KEYSTORE` (the keystore file), `KESTREL_KEYSTORE_PASSWORD`, `KESTREL_KEY_ALIAS` and `KESTREL_KEY_PASSWORD` name a key; otherwise Gradle writes `app-release-unsigned.apk` (design spec, section 17). `scripts\install.ps1 -Serial $serial -Release` sets them to this computer's debug key, builds the release APK and installs it over the debug build, which keeps Kestrel's data; the release build has no test hooks, so `scripts\install.ps1 -Serial $serial` puts the debug build back afterwards.

The first build downloads sherpa-onnx's Android library (39 MB), which contains the speech engines, from sherpa-onnx's GitHub release. Gradle checks its SHA-256 hash against `gradle/verification-metadata.xml`. The library contains its own copy of ONNX Runtime, so a new version of sherpa-onnx needs a new audit of that copy (`audit/rules.txt`) and a new hash.

`scripts\test-scripts.ps1` tests the PowerShell scripts with Pester in Windows PowerShell 5.1 and in PowerShell 7, and checks them with PSScriptAnalyzer; the comment at its top lists the modules that it needs.

Gradle and the Kotlin compiler keep running in the background between builds. During a build they use about 3 GB and 2 GB of memory. They stop by themselves 15 minutes after the last build, and `scripts\gradle.ps1 --stop` stops them at once. Gradle runs them on Java 21, as `gradle/gradle-daemon-jvm.properties` asks, so a Gradle that you start from another JDK, such as the one that `JAVA_HOME` names, uses the same processes as `scripts\gradle.ps1`, as long as Android Studio's JDK is the only Java 21 on the computer.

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

A release is a tag `v<version>`, such as `v1.0.0`, whose version equals the app's `versionName` in `app/build.gradle.kts` (design spec, section 17). The workflow `.github/workflows/release.yml` runs for every pushed tag that starts with `v`: it checks the release's notes (below), runs CI's checks (the audit's own tests, the unit tests, Android lint, ktlint, the build of the device tests' APKs and the privacy audit), decodes the release key from the repository's secrets into the runner's temporary folder, builds the signed release APK, refuses an APK whose version differs from the tag's, that carries a debug key, or whose only signer is not the release key (by its certificate's SHA-256 digest, which the workflow pins), and creates a GitHub release with `kestrel-<version>.apk` and `kestrel-<version>.apk.sha256`, whose text is the release's notes. A tag with a hyphen, such as `v1.0.0-rc.1`, makes a pre-release.

Each version's notes are `docs/release-notes/<version>.md`, which its pre-releases share: what the version brings, and a section `## Known gaps` with one line `- …` for each known gap of the release, or `- None known.`. Right after the checkout, before CI's checks and the release key, the workflow refuses a tag whose notes are missing or name no gap (`scripts\lib\ReleaseNotes.ps1`), and publishes the notes file that this check found; and `scripts\test-scripts.ps1` checks every notes file in that folder.

`scripts\upgrade-test.ps1 -From <the previous release's APK> -To <the new release's APK>` checks that an update keeps Kestrel's data: it makes the disposable AVD `kestrel-release-test` from kestrel-api37's system image, installs the old release-signed APK, makes data through Kestrel's screens (test mode switched, and a vLLM profile with a key against a stub model server on this computer, reached through `adb reverse`), installs the new APK over it, checks the data, including that the network log's entry is still the old release's and that the profile's key still reaches the stub, and then, whatever happened, stops the emulator with every process that it started and deletes the AVD; it ends with exit code 1 when a check or that cleanup failed. When a step of the test failed, it also leaves the last screen description that it read in `eval-results\upgrade-test-screen.xml`, so that a stop at a screen can be compared with the screen without a second reader of the screen during the run, which disturbs the test's own. Release-signed APKs go only there: kestrel-api37's debug build holds the owner's data, and Android installs an update only with the installed app's signer.

The release key is in the repository's four secrets: `KESTREL_KEYSTORE_BASE64` (the PKCS12 keystore in base64), `KESTREL_KEYSTORE_PASSWORD`, `KESTREL_KEY_ALIAS` and `KESTREL_KEY_PASSWORD`. Outside GitHub, it is only in `%LOCALAPPDATA%\Kestrel\release-key` on the owner's computer, with its password protected for his Windows account, and in his own backup; it is never committed. Without the same key, a later release cannot install over an earlier one.

Before a tag, follow the release checklist, [docs/release-checklist.md](release-checklist.md) (design spec, section 18.6). It names the command of each step and what "passes" means: the version first; CI on `main`; the release candidate on the test devices; the device tests, listening's start and memory checks and the dry suites on `kestrel-api37`; the task suite with `--compare` against its baseline and the multi-turn tasks live, on `kestrel-api37` and on the Galaxy A71 while it is connected; the injection suite; the egress lists; the voice evaluation; the release build on `kestrel-api37`; the devices put back; the release notes and their known gaps; the pre-release and the update from the previous release on a disposable AVD; and the tag with the check of the published release, its hash and its signer's digest.
