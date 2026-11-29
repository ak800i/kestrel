// A stand-in for git in the tests of scripts\sync-catalog.ps1. New-FakeProgram (FakeProgram.ps1) compiles it into a console
// program, which runs in a process of its own, as git does. It understands 'git -C <folder> <command> ...' and keeps its
// state in the JSON file whose path is in the environment variable KESTREL_FAKE_GIT:
//   fail   the command that fails with exit code 128 and an error line, as git fails; empty for none
//   calls  every call's arguments after the folder, joined with spaces, in order
// 'init' makes the folder's .git folder, so that a second run sees a repository, and 'fetch' writes a progress line to
// standard error, as git does.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;

public static class FakeGit {
    public static int Main(string[] args) {
        string statePath = Environment.GetEnvironmentVariable("KESTREL_FAKE_GIT");
        if (string.IsNullOrEmpty(statePath) || !File.Exists(statePath)) {
            Console.Error.WriteLine("fake git: KESTREL_FAKE_GIT must name an existing state file");
            return 1;
        }
        if (args.Length < 3 || !Same(args[0], "-C")) {
            Console.Error.WriteLine("fake git: unsupported arguments: " + string.Join(" ", args));
            return 1;
        }
        string folder = args[1];
        string command = args[2];
        JsonObject state = (JsonObject)FakeJson.Parse(File.ReadAllText(statePath));
        string fail = FakeJson.Text(state["fail"]);
        List<string> calls = FakeJson.Texts(state["calls"], false);
        calls.Add(string.Join(" ", args.Skip(2)));
        JsonObject saved = new JsonObject();
        saved["fail"] = fail;
        saved["calls"] = calls;
        File.WriteAllText(statePath, FakeJson.Write(saved));
        if (Same(command, fail)) {
            Console.Error.WriteLine("fatal: " + command + " failed");
            return 128;
        }
        if (Same(command, "init")) Directory.CreateDirectory(Path.Combine(folder, ".git"));
        if (Same(command, "fetch")) Console.Error.WriteLine("From https://github.com/openclaw/openclaw");
        return 0;
    }

    private static bool Same(string a, string b) { return string.Equals(a, b, StringComparison.OrdinalIgnoreCase); }
}
