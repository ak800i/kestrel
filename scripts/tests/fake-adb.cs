// A stand-in for adb in the tests of scripts\lib\Kestrel.ps1, scripts\lib\DeviceGuard.ps1, scripts\connected-test.ps1 and
// scripts\a71-providers.ps1. New-FakeProgram (FakeProgram.ps1) compiles it into a console program, which runs in a process
// of its own, as adb does, so that its error lines reach the scripts as a native program's error output, which Windows
// PowerShell 5.1 and PowerShell 7 handle differently. A compiled program starts in a fraction of the time that a
// PowerShell process needs, and the tests start it about a thousand times in each shell.
// It understands 'adb -s <serial> get-state', 'adb -s <serial> install -r <apk>', 'adb -s <serial> shell getprop
// <property>' for the properties that Assert-TestDevice reads, and 'adb -s <serial> shell "<command>"' for the settings
// commands, the 'cmd statusbar set-tiles', the package commands ('pm list packages', 'pm path', 'dumpsys package', 'pm uninstall',
// 'pm grant', 'pm revoke', 'pm clear-permission-flags', which changes nothing here, and 'am force-stop'), 'unzip -p' of an installed APK, 'sync', 'dumpsys account', 'pidof dev.kestrel ||
// true', and the 'content call' and other 'am' commands that start Kestrel's process, that the helpers send, also inside the check
// of Format-TestDeviceCommand. It keeps the device's state in the JSON file whose path is in the environment variable
// KESTREL_FAKE_ADB:
//   avd         the device's ro.boot.qemu.avd_name, empty for a phone
//   model       the device's ro.product.model
//   settings    names and values of the secure settings; a missing name is an unset setting
//   keepsTiles  whether SystemUI keeps the list of Quick Settings tiles itself, as on Android 17 (observed): set-tiles
//               writes the list to sysui_qs_tiles, and SystemUI writes its own list back over a 'settings put' of that
//               setting. Otherwise SystemUI follows the setting, and set-tiles changes nothing.
//   packages    the installed packages, each with its first-install time, which 'dumpsys package' shows for user 0
//   apks        the files in the APK of an installed package, by package and by path in the APK, such as
//               'assets/kestrel/database-version.txt', which 'unzip -p' prints; 'pm path' names the APK
//   granted     each package's granted install permissions, such as :testapp's DUMP after 'pm grant', which 'dumpsys package'
//               shows as its install permissions and 'pm grant' and 'pm revoke' change
//   accounts    how many Google accounts 'dumpsys account' lists
//   sdk         the device's ro.build.version.sdk; 37 when it is missing
//   accessibility  Android's accessibility manager, as AOSP's AccessibilityManagerService keeps it: the components that it
//               has bound ('bound'), is binding ('binding') or holds as crashed ('crashed'), those that it never
//               finishes binding ('neverBinds'), and those that request the accessibility button ('requestsButton'). A
//               write of enabled_accessibility_services that changes the set of services (Android reads the list as a
//               set, so a change of order alone is none) drops every component that the set no longer holds from the
//               crashed set, and from the binding set from API 34 on; it unbinds such a component, and clears the
//               shortcut and button targets of one that requests the button; and it binds each listed component that is
//               in none of the sets, while one that never binds stays binding. With 'unbindsLate', the unbind and the
//               clearing of the targets come only at the next 'dumpsys accessibility' ('pendingUnbind'), as Android
//               unbinds a moment after the write. 'dumpsys accessibility' and 'dumpsys activity services <component>'
//               show the state.
//   failures    how many of the next settings commands fail, as a busy device fails them: 'Bad arguments' and no marker
//   installFails  whether 'adb install' fails, as on a full device
//   installs    the files of the APK that 'adb install' puts in place of each package's, by package, as in 'apks'
//   unreadableApks  the packages whose APK the device's unzip cannot open
//   frozen      whether the device's shell never answers, as a frozen emulator's: every 'shell' call waits 20 s and fails
//   pids        the answers of 'pidof dev.kestrel' in turn, each a process id or empty for none; the last one stays
//   settingsRows  Kestrel's settings rows by name, each as a text that stands for its stored bytes
//   damagedRows the rows of settingsRows that fail their check. A 'content call' or an 'am' command other than
//               'am force-stop' starts Kestrel's process; when its APK has no build/traits.txt that names
//               strict-legacy-reads, the start reads the old routines with repairs, as a plan 8E build does, and deletes
//               every damaged row (plan 8F)
//   calls       every settings command that it received and did not refuse, in order, without the check, and each
//               install as 'install -r <apk>'
//   refused     every settings command that the check kept from running, in order
//   screen      the bytes, in Base64, that 'adb -s <serial> exec-out screencap -p' writes to its output
//   tree        the text that 'adb -s <serial> exec-out uiautomator dump /dev/tty' writes before uiautomator's own line
// An 'exec-out' command goes through the same check as a settings command, and 'calls' and 'refused' name it with
// 'exec-out ' before it in 'calls'.
// The serial 'missing' stands for a device that adb cannot find. Error lines go to standard error, as adb's do. Names and
// commands compare regardless of case, and components with their case, as in PowerShell.
using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;

public static class FakeAdb {
    private static readonly string[] AccessibilitySets = { "bound", "binding", "crashed", "neverBinds", "requestsButton", "pendingUnbind" };
    private static readonly string[] ShortcutTargets = {
        "accessibility_shortcut_target_service", "accessibility_button_targets", "accessibility_qs_targets", "accessibility_gesture_targets"
    };

    private static string statePath;
    private static string avd;
    private static string model;
    private static int sdk;
    private static JsonObject settings;
    private static JsonObject packages;
    private static JsonObject apks;
    private static JsonObject granted;
    private static int accounts;
    private static Dictionary<string, List<string>> accessibility;
    private static bool unbindsLate;
    private static bool keepsTiles;
    private static int failures;
    private static bool installFails;
    private static JsonObject installs;
    private static List<string> unreadableApks;
    private static List<string> pids;
    private static JsonObject settingsRows;
    private static List<string> damagedRows;
    private static List<string> calls;
    private static List<string> refused;
    private static string screen;
    private static string tree;

    public static int Main(string[] args) {
        statePath = Environment.GetEnvironmentVariable("KESTREL_FAKE_ADB");
        if (string.IsNullOrEmpty(statePath) || !File.Exists(statePath)) {
            Console.Error.WriteLine("fake adb: KESTREL_FAKE_ADB must name an existing state file");
            return 1;
        }
        bool getState = args.Length == 3 && Same(args[0], "-s") && Same(args[2], "get-state");
        bool install = args.Length == 5 && Same(args[0], "-s") && Same(args[2], "install") && Same(args[3], "-r");
        bool execOut = args.Length >= 4 && Same(args[0], "-s") && Same(args[2], "exec-out");
        if (!getState && !install && !execOut && (args.Length < 4 || !Same(args[0], "-s") || !Same(args[2], "shell"))) {
            Console.Error.WriteLine("fake adb: unsupported arguments: " + string.Join(" ", args));
            return 1;
        }
        string serial = args[1];
        if (Same(serial, "missing")) {
            Console.Error.WriteLine("adb.exe: device '" + serial + "' not found");
            return 1;
        }
        if (getState) {
            Console.Out.WriteLine("device");
            return 0;
        }
        // adb joins the words after 'shell' into one command line for the device's shell.
        string command = string.Join(" ", args.Skip(3));

        JsonObject state = (JsonObject)FakeJson.Parse(File.ReadAllText(statePath));
        // A frozen emulator: adb's server still lists it, but its shell never answers.
        if (FakeJson.Truthy(state["frozen"])) {
            System.Threading.Thread.Sleep(20000);
            return 1;
        }
        avd = FakeJson.Text(state["avd"]);
        model = FakeJson.Text(state["model"]);
        sdk = FakeJson.Truthy(state["sdk"]) ? FakeJson.Number(state["sdk"]) : 37;
        Dictionary<string, string> properties = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) {
            { "ro.boot.qemu.avd_name", avd }, { "ro.product.model", model }, { "ro.build.version.sdk", sdk.ToString(CultureInfo.InvariantCulture) }
        };
        Match match = Regex.Match(command, @"^getprop (\S+)$", RegexOptions.IgnoreCase);
        if (match.Success) {
            Console.Out.WriteLine(Property(properties, match.Groups[1].Value));
            return 0;
        }
        settings = new JsonObject();
        JsonObject savedSettings = state["settings"] as JsonObject;
        if (savedSettings != null) foreach (KeyValuePair<string, object> pair in savedSettings) settings[pair.Key] = FakeJson.Text(pair.Value);
        packages = new JsonObject();
        JsonObject savedPackages = state["packages"] as JsonObject;
        if (savedPackages != null) foreach (KeyValuePair<string, object> pair in savedPackages) packages[pair.Key] = FakeJson.Text(pair.Value);
        apks = state["apks"] as JsonObject ?? new JsonObject();
        granted = new JsonObject();
        JsonObject savedGranted = state["granted"] as JsonObject;
        if (savedGranted != null) foreach (KeyValuePair<string, object> pair in savedGranted) granted[pair.Key] = FakeJson.Texts(pair.Value, true);
        accounts = FakeJson.Number(state["accounts"]);
        JsonObject savedAccessibility = state["accessibility"] as JsonObject ?? new JsonObject();
        accessibility = new Dictionary<string, List<string>>();
        foreach (string set in AccessibilitySets) accessibility[set] = FakeJson.Texts(savedAccessibility[set], true);
        unbindsLate = FakeJson.Truthy(savedAccessibility["unbindsLate"]);
        keepsTiles = FakeJson.Truthy(state["keepsTiles"]);
        failures = FakeJson.Number(state["failures"]);
        installFails = FakeJson.Truthy(state["installFails"]);
        installs = state["installs"] as JsonObject ?? new JsonObject();
        unreadableApks = FakeJson.Texts(state["unreadableApks"], true);
        pids = FakeJson.Texts(state["pids"], false);
        settingsRows = state["settingsRows"] as JsonObject ?? new JsonObject();
        damagedRows = FakeJson.Texts(state["damagedRows"], true);
        calls = FakeJson.Texts(state["calls"], false);
        refused = FakeJson.Texts(state["refused"], false);
        screen = FakeJson.Text(state["screen"]);
        tree = FakeJson.Text(state["tree"]);

        // 'adb install -r <apk>', as adb prints it; with 'installFails' it fails as on a full device.
        if (install) {
            calls.Add("install -r " + args[4]);
            if (installFails) {
                SaveState();
                Console.Out.WriteLine("Performing Streamed Install");
                Console.Error.WriteLine("adb: failed to install " + args[4] + ": Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]");
                return 1;
            }
            // The install puts its APK in place of the package's.
            foreach (string package in installs.Names) apks[package] = installs[package];
            SaveState();
            Console.Out.WriteLine("Performing Streamed Install");
            Console.Out.WriteLine("Success");
            return 0;
        }

        // The check that Format-TestDeviceCommand puts around a command. The commands in the warnings, which the owner
        // pastes, have none.
        bool accepted = true;
        match = Regex.Match(command, @"^case \$\(getprop (\S+)\) in (\S+)\) (.*);; \*\) echo kestrel-refused;; esac$", RegexOptions.IgnoreCase);
        if (match.Success) {
            command = match.Groups[3].Value;
            // As the device's shell matches a 'case' pattern, in which '*' stands for any text.
            accepted = Like(Property(properties, match.Groups[1].Value), match.Groups[2].Value);
        }
        if (failures > 0) {
            failures--;
            calls.Add(command);
            SaveState();
            Console.Error.WriteLine("Bad arguments");
            return 255;
        }
        if (!accepted) {
            refused.Add(command);
            SaveState();
            Console.Out.WriteLine("kestrel-refused");
            return 0;
        }
        // 'exec-out' writes the command's output to adb's output as it is, byte for byte.
        if (execOut) {
            calls.Add("exec-out " + command);
            SaveState();
            byte[] bytes;
            if (Same(command, "screencap -p")) {
                bytes = Convert.FromBase64String(screen ?? "");
            } else if (Same(command, "uiautomator dump /dev/tty")) {
                bytes = System.Text.Encoding.UTF8.GetBytes((tree ?? "") + "UI hierchary dumped to: /dev/tty\n");
            } else {
                Console.Error.WriteLine("fake adb: unsupported exec-out command: " + command);
                return 1;
            }
            using (Stream output = Console.OpenStandardOutput()) output.Write(bytes, 0, bytes.Length);
            return 0;
        }
        calls.Add(command);
        // The helpers end every command with this marker; the commands in their warnings, which the owner pastes, have none.
        const string marker = " && echo && echo kestrel-end";
        bool withMarker = command.EndsWith(marker, StringComparison.Ordinal);
        string deviceCommand = withMarker ? command.Substring(0, command.Length - marker.Length) : command;
        List<string> lines = new List<string>();
        // 'printf %s <text>' prints the text without a final line break, as One UI's 'dumpsys accessibility' ends its answer.
        string partial = null;
        if ((match = Matches(deviceCommand, @"^getprop (\S+)$")).Success) {
            lines.Add(Property(properties, match.Groups[1].Value));
        } else if ((match = Matches(deviceCommand, @"^printf %s (\S+)$")).Success) {
            partial = match.Groups[1].Value;
        } else if ((match = Matches(deviceCommand, @"^settings get secure (\S+)$")).Success) {
            string name = match.Groups[1].Value;
            lines.Add(settings.Contains(name) ? (string)settings[name] : "null");
        } else if (Matches(deviceCommand, @"^settings put secure (\S+) '").Success) {
            // As in the device's shell, a single quote ends the quoted value, so a quote inside the value must be written '\''.
            match = Matches(deviceCommand, @"^settings put secure (\S+) '((?:[^']|'\\'')*)'$");
            if (!match.Success) return Fail("/system/bin/sh: no closing quote", 1);
            string name = match.Groups[1].Value;
            List<string> before = EnabledServices();
            // A SystemUI that keeps the list of tiles writes its own list back over the setting.
            if (!(keepsTiles && Same(name, "sysui_qs_tiles"))) settings[name] = match.Groups[2].Value.Replace("'\\''", "'");
            if (Same(name, "enabled_accessibility_services")) UpdateAccessibility(before);
        } else if (Matches(deviceCommand, @"^cmd statusbar set-tiles '").Success) {
            match = Matches(deviceCommand, @"^cmd statusbar set-tiles '((?:[^']|'\\'')*)'$");
            if (!match.Success) return Fail("/system/bin/sh: no closing quote", 1);
            if (keepsTiles) settings["sysui_qs_tiles"] = match.Groups[1].Value.Replace("'\\''", "'");
        } else if ((match = Matches(deviceCommand, @"^settings delete secure (\S+)$")).Success) {
            string name = match.Groups[1].Value;
            lines.Add("Deleted " + (settings.Contains(name) ? 1 : 0) + " rows");
            List<string> before = EnabledServices();
            settings.Remove(name);
            if (Same(name, "enabled_accessibility_services")) UpdateAccessibility(before);
        } else if ((match = Matches(deviceCommand, @"^pm list packages (\S+)$")).Success) {
            // As on the device, every package whose name contains the text.
            string text = match.Groups[1].Value;
            lines.AddRange(packages.Names.Where(p => p.Contains(text)).OrderBy(p => p, StringComparer.CurrentCultureIgnoreCase).Select(p => "package:" + p));
        } else if ((match = Matches(deviceCommand, @"^pm path (\S+)$")).Success) {
            // As on the device, a package that is not installed prints nothing and fails, so the shell skips the marker.
            string package = match.Groups[1].Value;
            if (!packages.Contains(package)) {
                SaveState();
                return 1;
            }
            lines.Add("package:" + ApkPath(package));
        } else if ((match = Matches(deviceCommand, @"^unzip -p '([^']+)' (\S+)$")).Success) {
            // As the device's unzip, it prints nothing for a path that the APK does not have, and fails for an APK that it
            // cannot open.
            string path = match.Groups[1].Value;
            string package = packages.Names.FirstOrDefault(p => ApkPath(p) == path);
            if (package == null || unreadableApks.Contains(package)) return Fail("unzip: couldn't open " + path + ": I/O error", 1);
            JsonObject files = apks[package] as JsonObject;
            if (files != null && files.Contains(match.Groups[2].Value)) partial = FakeJson.Text(files[match.Groups[2].Value]);
        } else if ((match = Matches(deviceCommand, @"^dumpsys package (\S+)$")).Success) {
            string package = match.Groups[1].Value;
            if (packages.Contains(package)) {
                lines.AddRange(new[] {
                    "Packages:", "  Package [" + package + "] (1a2b3c):", "    versionCode=1 minSdk=31 targetSdk=37",
                    "    User 0: ceDataInode=4242 installed=true hidden=false suspended=false stopped=false", "      installReason=0",
                    "      firstInstallTime=" + packages[package], "      uninstallReason=0", "    install permissions:"
                });
                lines.AddRange(Granted(package).Select(permission => "      " + permission + ": granted=true"));
            }
        } else if ((match = Matches(deviceCommand, @"^pm (grant|revoke) (\S+) (\S+)$")).Success) {
            string verb = match.Groups[1].Value, package = match.Groups[2].Value, permission = match.Groups[3].Value;
            if (!packages.Contains(package)) {
                SaveState();
                Console.Error.WriteLine("Exception occurred while executing '" + verb + "':");
                Console.Error.WriteLine("java.lang.IllegalArgumentException: Unknown package: " + package);
                return 255;
            }
            List<string> held = Granted(package).Where(p => !Same(p, permission)).ToList();
            if (Same(verb, "grant")) held.Add(permission);
            granted[package] = held;
        } else if ((match = Matches(deviceCommand, @"^pm clear-permission-flags (\S+) (\S+)( \S+)+$")).Success) {
            // The fake keeps no permission flags, so clearing them changes nothing.
            if (!packages.Contains(match.Groups[1].Value)) return Fail("java.lang.IllegalArgumentException: Unknown package: " + match.Groups[1].Value, 255);
        } else if ((match = Matches(deviceCommand, @"^pm uninstall (\S+)$")).Success) {
            string package = match.Groups[1].Value;
            if (!packages.Contains(package)) {
                // The device's shell then skips the marker.
                SaveState();
                Console.Out.WriteLine("Failure [DELETE_FAILED_INTERNAL_ERROR]");
                return 1;
            }
            packages.Remove(package);
            lines.Add("Success");
        } else if (Same(deviceCommand, "sync")) {
            // It writes nothing that the fake keeps, and prints nothing, as on the device.
        } else if (Matches(deviceCommand, @"^am force-stop \S+$").Success) {
            // It changes nothing that the fake keeps.
        } else if (Same(deviceCommand, "pidof dev.kestrel || true")) {
            string pid = pids.Count > 0 ? pids[0] : "";
            if (pids.Count > 1) pids.RemoveAt(0);
            if (pid.Length > 0) lines.Add(pid);
        } else if (Matches(deviceCommand, @"^(content call|am) ").Success) {
            // Kestrel's process starts; a build without strict reads of the old routines deletes the damaged rows.
            if (!StrictLegacyReads()) {
                foreach (string name in damagedRows) settingsRows.Remove(name);
                damagedRows = new List<string>();
            }
        } else if (Same(deviceCommand, "dumpsys account")) {
            lines.Add("Accounts: " + accounts);
            for (int number = 1; number <= accounts; number++) lines.Add("  Account {name=account" + number + "@example.com, type=com.google}");
        } else if (Same(deviceCommand, "dumpsys accessibility")) {
            CompleteUnbind(accessibility["pendingUnbind"]);
            accessibility["pendingUnbind"] = new List<string>();
            string labels = string.Join(", ", accessibility["bound"].Select(c => "Service[label=" + Regex.Split(c, "[/.]").Last() + ", feedbackType[FEEDBACK_GENERIC]]"));
            lines.AddRange(new[] {
                "ACCESSIBILITY MANAGER (dumpsys accessibility)", "currentUserId=0", "User state[",
                "     attributes:{id=0, touchExplorationEnabled=false}", "     Bound services:{" + labels + "}",
                "     Enabled services:" + ServiceSet(EnabledServices()), "     Binding services:" + ServiceSet(accessibility["binding"]),
                "     Crashed services:" + ServiceSet(accessibility["crashed"]), "User state[", "     attributes:{id=10, touchExplorationEnabled=false}",
                "     Bound services:{}", "     Enabled services:{}", "     Binding services:{}", "     Crashed services:{}", "}]"
            });
        } else if ((match = Matches(deviceCommand, @"^dumpsys activity services (\S+)$")).Success) {
            string component = match.Groups[1].Value;
            lines.Add("ACTIVITY MANAGER SERVICES (dumpsys activity services)");
            if (accessibility["bound"].Contains(component)) {
                lines.Add("  * ServiceRecord{1a2b u0 " + component + "}");
                lines.Add("    app=ProcessRecord{3c4d 4242:dev.kestrel/u0a353}");
            } else {
                lines.Add("  (nothing)");
            }
        } else if (Same(deviceCommand, "settings list secure")) {
            lines.AddRange(settings.Names.Select(name => name + "=" + settings[name]));
        } else {
            return Fail("fake adb: unsupported shell command: " + deviceCommand, 1);
        }
        SaveState();
        foreach (string line in lines) Console.Out.WriteLine(line);
        if (partial != null) Console.Out.Write(partial);
        // As on the device, the first echo ends a last line that has no line break, or else prints an empty line.
        if (withMarker) {
            Console.Out.WriteLine("");
            Console.Out.WriteLine("kestrel-end");
        }
        return 0;
    }

    // Whether Kestrel's installed APK says, in its build/traits.txt, that it reads the old routines only strictly.
    private static bool StrictLegacyReads() {
        JsonObject files = apks["dev.kestrel"] as JsonObject;
        if (files == null || !files.Contains("assets/build/traits.txt")) return false;
        return FakeJson.Text(files["assets/build/traits.txt"]).Split('\n').Any(line => line.Trim() == "strict-legacy-reads");
    }

    // The path of a package's APK, as 'pm path' names it.
    private static string ApkPath(string package) { return "/data/app/~~fake==/" + package + "-fake==/base.apk"; }
    private static bool Same(string a, string b) { return string.Equals(a, b, StringComparison.OrdinalIgnoreCase); }

    private static Match Matches(string text, string pattern) { return Regex.Match(text, pattern, RegexOptions.IgnoreCase); }

    private static string Property(Dictionary<string, string> properties, string name) {
        string value;
        return properties.TryGetValue(name, out value) ? value : "";
    }

    // Whether the text matches the pattern, in which '*' stands for any text and '?' for any character.
    private static bool Like(string text, string pattern) {
        string regex = "^" + Regex.Escape(pattern).Replace(@"\*", ".*").Replace(@"\?", ".") + "$";
        return Regex.IsMatch(text, regex, RegexOptions.IgnoreCase | RegexOptions.Singleline);
    }

    private static int Fail(string message, int code) {
        SaveState();
        Console.Error.WriteLine(message);
        return code;
    }

    private static List<string> Granted(string package) {
        List<string> held = granted[package] as List<string>;
        return held != null ? new List<string>(held) : new List<string>();
    }

    private static void SaveState() {
        JsonObject access = new JsonObject();
        foreach (string set in AccessibilitySets) access[set] = accessibility[set];
        access["unbindsLate"] = unbindsLate;
        JsonObject state = new JsonObject();
        state["avd"] = avd;
        state["model"] = model;
        state["sdk"] = sdk;
        state["settings"] = settings;
        state["packages"] = packages;
        state["apks"] = apks;
        state["granted"] = granted;
        state["accounts"] = accounts;
        state["accessibility"] = access;
        state["keepsTiles"] = keepsTiles;
        state["failures"] = failures;
        state["installFails"] = installFails;
        state["installs"] = installs;
        state["unreadableApks"] = unreadableApks;
        state["pids"] = pids;
        state["settingsRows"] = settingsRows;
        state["damagedRows"] = damagedRows;
        state["calls"] = calls;
        state["refused"] = refused;
        state["screen"] = screen;
        state["tree"] = tree;
        File.WriteAllText(statePath, FakeJson.Write(state));
    }

    // Android reads each service with ComponentName.unflattenFromString, which also takes the short form 'pkg/.Cls'.
    private static List<string> EnabledServices() {
        return FakeJson.Text(settings["enabled_accessibility_services"]).Split(':').Where(s => s.Length > 0).Select(FullComponent).ToList();
    }

    private static string FullComponent(string component) {
        int slash = component.IndexOf('/');
        if (slash < 0 || slash + 1 >= component.Length || component[slash + 1] != '.') return component;
        return component.Substring(0, slash + 1) + component.Substring(0, slash) + component.Substring(slash + 1);
    }

    // Unbinds the components, and clears the shortcut and button targets of each one that requests the button.
    private static void CompleteUnbind(List<string> components) {
        foreach (string component in components.Where(c => accessibility["requestsButton"].Contains(c)).ToList()) {
            foreach (string target in ShortcutTargets) {
                if (settings.Contains(target)) {
                    settings[target] = string.Join(":", ((string)settings[target]).Split(':').Where(t => t.Length > 0 && t != component));
                }
            }
        }
        accessibility["bound"] = accessibility["bound"].Where(c => !components.Contains(c)).ToList();
    }

    // What the accessibility manager's settings observer does after a write of enabled_accessibility_services.
    private static void UpdateAccessibility(List<string> before) {
        List<string> enabled = EnabledServices();
        if (new HashSet<string>(before, StringComparer.Ordinal).SetEquals(enabled)) return;
        string[] sets = sdk >= 34 ? new[] { "binding", "crashed" } : new[] { "crashed" };
        List<string> leaving = accessibility["bound"].Where(c => !enabled.Contains(c)).ToList();
        if (unbindsLate) accessibility["pendingUnbind"].AddRange(leaving); else CompleteUnbind(leaving);
        foreach (string set in sets) accessibility[set] = accessibility[set].Where(c => enabled.Contains(c)).ToList();
        foreach (string component in enabled) {
            if (accessibility["bound"].Contains(component) || accessibility["binding"].Contains(component) || accessibility["crashed"].Contains(component)) continue;
            string set = accessibility["neverBinds"].Contains(component) ? "binding" : "bound";
            accessibility[set].Add(component);
        }
    }

    private static string ServiceSet(IEnumerable<string> components) {
        return "{" + string.Join(", ", components.Select(c => "{" + c + "}")) + "}";
    }
}
