// A stand-in for adb in the tests of scripts\lib\Models.ps1. New-FakeProgram (FakeProgram.ps1) compiles it into a console
// program, which runs in a process of its own, as adb does, so that its error lines reach the scripts as a native
// program's error output.
// It keeps the files of a fake device in a folder on this computer and understands the commands that Push-ModelFiles
// sends: 'adb -s <serial> push <file> <device path>', and 'adb -s <serial> shell "<command>"' for these commands, each
// followed by ' && echo && echo kestrel-end' and inside the check of Format-TestDeviceCommand, for which it is kestrel-api37:
//   pm path dev.kestrel || true
//   am start -n dev.kestrel/dev.kestrel.app.MainActivity    (creates Kestrel's models folder, as Kestrel does when it starts)
//   test -d '<folder>' && echo yes || echo no
//   mkdir -p '<folder>'                                      (creates the missing folders of the path, owned by the shell)
//   if [ ! -d '<folder>' ]; then echo missing; elif [ -O '<folder>' ]; then echo shell; elif [ -w '<folder>' ] && [ -x '<folder>' ]; then echo writable; else echo closed; fi
//   chmod 2775 '<folder>'                                    (only on a folder that the shell owns, as on the device)
//   stat -c '%U:%G %a' '<folder>'
//   stat -c %s '<file>' 2>/dev/null || echo missing
//   sha256sum '<file>'
// The JSON file whose path is in the environment variable KESTREL_FAKE_ADB holds the device's state:
//   root       the folder on this computer that stands for the device's '/'
//   installed  whether Kestrel is installed
//   folders    each folder's owner, 'shell' or 'kestrel', and mode, in the order in which they came to be. As on
//              kestrel-api37, a folder that the shell creates has the mode 2770, Kestrel's folders have the group
//              ext_data_rw, of which the shell is a member, and the shell may create files only where it owns the folder
//              or the group may write.
//   corrupt    the device paths whose push writes a copy with other content, as a broken transfer would
//   calls      every command that it received, in order, with 'push <device path>' for a push
// Error lines go to standard error, as adb's do. Names and commands compare regardless of case, as in PowerShell.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

public static class FakeAdbFiles {
    private const string Models = "/sdcard/Android/data/dev.kestrel/files/models";

    private static string statePath;
    private static string root;
    private static bool installed;
    private static JsonObject folders;
    private static List<string> corrupt;
    private static List<string> calls;

    // Ends the program with an error line and exit code 1, after the state is saved.
    private class Stop : Exception {
        public Stop(string message) : base(message) { }
    }

    public static int Main(string[] args) {
        statePath = Environment.GetEnvironmentVariable("KESTREL_FAKE_ADB");
        if (string.IsNullOrEmpty(statePath) || !File.Exists(statePath)) {
            Console.Error.WriteLine("fake adb: KESTREL_FAKE_ADB must name an existing state file");
            return 1;
        }
        JsonObject state = (JsonObject)FakeJson.Parse(File.ReadAllText(statePath));
        root = FakeJson.Text(state["root"]);
        installed = FakeJson.Truthy(state["installed"]);
        folders = new JsonObject();
        JsonObject savedFolders = state["folders"] as JsonObject;
        if (savedFolders != null) {
            foreach (KeyValuePair<string, object> pair in savedFolders) {
                JsonObject saved = (JsonObject)pair.Value;
                JsonObject folder = new JsonObject();
                folder["owner"] = FakeJson.Text(saved["owner"]);
                folder["mode"] = FakeJson.Text(saved["mode"]);
                folders[pair.Key] = folder;
            }
        }
        calls = FakeJson.Texts(state["calls"], false);
        corrupt = FakeJson.Texts(state["corrupt"], false);
        try {
            return Run(args);
        } catch (Stop stop) {
            SaveState();
            Console.Error.WriteLine(stop.Message);
            return 1;
        }
    }

    private static int Run(string[] args) {
        if (args.Length < 4 || !Same(args[0], "-s")) throw new Stop("fake adb: unsupported arguments: " + string.Join(" ", args));

        if (Same(args[2], "push")) {
            string source = args[3], devicePath = args[4];
            calls.Add("push " + devicePath);
            string target = LocalPath(devicePath);
            if (!Directory.Exists(Path.GetDirectoryName(target))) {
                throw new Stop("adb: error: failed to copy '" + source + "' to '" + devicePath + "': remote couldn't create file: No such file or directory");
            }
            if (!ShellWrites(Regex.Replace(devicePath, "/[^/]+$", ""))) {
                throw new Stop("adb: error: failed to copy '" + source + "' to '" + devicePath + "': remote couldn't create file: Permission denied");
            }
            File.Copy(source, target, true);
            if (corrupt.Any(p => Same(p, devicePath))) File.AppendAllText(target, "x");
            SaveState();
            Console.Out.WriteLine(source + ": 1 file pushed, 0 skipped.");
            return 0;
        }

        if (!Same(args[2], "shell")) throw new Stop("fake adb: unsupported arguments: " + string.Join(" ", args));
        string command = string.Join(" ", args.Skip(3));
        // The check that Format-TestDeviceCommand puts around a command. The fake device is kestrel-api37.
        Match match = Matches(command, @"^case \$\(getprop (\S+)\) in (\S+)\) (.*);; \*\) echo kestrel-refused;; esac$");
        if (match.Success) {
            command = match.Groups[3].Value;
            string property = Same(match.Groups[1].Value, "ro.boot.qemu.avd_name") ? "kestrel-api37"
                : Same(match.Groups[1].Value, "ro.product.model") ? "sdk_gphone64_x86_64" : "";
            if (!Like(property, match.Groups[2].Value)) {
                SaveState();
                Console.Out.WriteLine("kestrel-refused");
                return 0;
            }
        }
        calls.Add(command);
        const string marker = " && echo && echo kestrel-end";
        bool withMarker = command.EndsWith(marker, StringComparison.Ordinal);
        string deviceCommand = withMarker ? command.Substring(0, command.Length - marker.Length) : command;
        List<string> lines = new List<string>();
        if (Same(deviceCommand, "pm path dev.kestrel || true")) {
            if (installed) lines.Add("package:/data/app/dev.kestrel-1/base.apk");
        } else if (Same(deviceCommand, "am start -n dev.kestrel/dev.kestrel.app.MainActivity")) {
            if (installed && !folders.Contains(Models)) {
                Directory.CreateDirectory(LocalPath(Models));
                folders[Models] = Folder("kestrel", "2770");
            }
            lines.Add("Starting: Intent { cmp=dev.kestrel/.app.MainActivity }");
        } else if ((match = Matches(deviceCommand, @"^test -d '([^']+)' && echo yes \|\| echo no$")).Success) {
            lines.Add(Directory.Exists(LocalPath(match.Groups[1].Value)) ? "yes" : "no");
        } else if ((match = Matches(deviceCommand, @"^mkdir -p '([^']+)'$")).Success) {
            string[] segments = match.Groups[1].Value.TrimStart('/').Split('/');
            for (int count = 1; count <= segments.Length; count++) {
                string folder = "/" + string.Join("/", segments.Take(count));
                string local = LocalPath(folder);
                if (File.Exists(local)) throw new Stop("mkdir: '" + folder + "': File exists");
                if (Directory.Exists(local)) continue;
                string parent = Regex.Replace(folder, "/[^/]+$", "");
                if (folders.Contains(parent) && !ShellWrites(parent)) throw new Stop("mkdir: '" + folder + "': Permission denied");
                Directory.CreateDirectory(local);
                folders[folder] = Folder("shell", "2770");
            }
        } else if ((match = Matches(deviceCommand, @"^if \[ ! -d '([^']+)' \]; then echo missing; ")).Success && Same(deviceCommand, string.Format(
                "if [ ! -d '{0}' ]; then echo missing; elif [ -O '{0}' ]; then echo shell; elif [ -w '{0}' ] && [ -x '{0}' ]; then echo writable; else echo closed; fi",
                match.Groups[1].Value))) {
            string folder = match.Groups[1].Value;
            if (!Directory.Exists(LocalPath(folder))) lines.Add("missing");
            else if (Same(Owner(folder), "shell")) lines.Add("shell");
            else if (ShellWrites(folder)) lines.Add("writable");
            else lines.Add("closed");
        } else if ((match = Matches(deviceCommand, @"^chmod 2775 '([^']+)'$")).Success) {
            JsonObject folder = GetFolder(match.Groups[1].Value);
            if (!Same((string)folder["owner"], "shell")) throw new Stop("chmod: chmod '" + match.Groups[1].Value + "' to 42775: Operation not permitted");
            folder["mode"] = "2775";
        } else if ((match = Matches(deviceCommand, @"^stat -c '%U:%G %a' '([^']+)'$")).Success) {
            JsonObject folder = GetFolder(match.Groups[1].Value);
            string owner = (string)folder["owner"];
            string user = Same(owner, "shell") ? "shell" : Same(owner, "kestrel") ? "u0_a353" : "";
            lines.Add(user + ":ext_data_rw " + folder["mode"]);
        } else if ((match = Matches(deviceCommand, @"^stat -c %s '([^']+)' 2>/dev/null \|\| echo missing$")).Success) {
            string local = LocalPath(match.Groups[1].Value);
            lines.Add(File.Exists(local) ? new FileInfo(local).Length.ToString() : "missing");
        } else if ((match = Matches(deviceCommand, @"^sha256sum '([^']+)'$")).Success) {
            string local = LocalPath(match.Groups[1].Value);
            if (!File.Exists(local)) throw new Stop("sha256sum: " + match.Groups[1].Value + ": No such file or directory");
            using (SHA256 sha256 = SHA256.Create())
            using (FileStream stream = File.OpenRead(local)) {
                string hash = string.Concat(sha256.ComputeHash(stream).Select(b => b.ToString("x2")));
                lines.Add(hash + "  " + match.Groups[1].Value);
            }
        } else {
            throw new Stop("fake adb: unsupported command: " + deviceCommand);
        }
        SaveState();
        foreach (string line in lines) Console.Out.WriteLine(line);
        // As on the device, the first echo prints an empty line after an answer that ends with a line break.
        if (withMarker) {
            Console.Out.WriteLine("");
            Console.Out.WriteLine("kestrel-end");
        }
        return 0;
    }

    private static bool Same(string a, string b) { return string.Equals(a, b, StringComparison.OrdinalIgnoreCase); }

    private static Match Matches(string text, string pattern) { return Regex.Match(text, pattern, RegexOptions.IgnoreCase); }

    // Whether the text matches the pattern, in which '*' stands for any text and '?' for any character.
    private static bool Like(string text, string pattern) {
        string regex = "^" + Regex.Escape(pattern).Replace(@"\*", ".*").Replace(@"\?", ".") + "$";
        return Regex.IsMatch(text, regex, RegexOptions.IgnoreCase | RegexOptions.Singleline);
    }

    private static JsonObject Folder(string owner, string mode) {
        JsonObject folder = new JsonObject();
        folder["owner"] = owner;
        folder["mode"] = mode;
        return folder;
    }

    private static void SaveState() {
        JsonObject state = new JsonObject();
        state["root"] = root;
        state["installed"] = installed;
        state["folders"] = folders;
        state["corrupt"] = corrupt;
        state["calls"] = calls;
        File.WriteAllText(statePath, FakeJson.Write(state));
    }

    // The folder or file on this computer that stands for a path on the device.
    private static string LocalPath(string devicePath) {
        return Path.Combine(root, devicePath.TrimStart('/').Replace('/', Path.DirectorySeparatorChar));
    }

    // The owner and mode of a folder of the fake device.
    private static JsonObject GetFolder(string devicePath) {
        JsonObject folder = folders[devicePath] as JsonObject;
        if (folder == null) throw new Stop("fake adb: the test gave " + devicePath + " no owner");
        return folder;
    }

    private static string Owner(string devicePath) { return (string)GetFolder(devicePath)["owner"]; }

    // Whether the shell may create files in a folder: as its owner, or through the group ext_data_rw.
    private static bool ShellWrites(string devicePath) {
        JsonObject folder = GetFolder(devicePath);
        string mode = (string)folder["mode"];
        return Same((string)folder["owner"], "shell") || (mode.Length > 2 && (mode[2] == '3' || mode[2] == '7'));
    }
}
