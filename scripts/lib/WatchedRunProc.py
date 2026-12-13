"""Linux process readings for the watchdog and emulator capacity checks. Output is JSON, not ps text."""

import json
import os
from pathlib import Path
import re
import select
import signal
import sys


PROC = Path("/proc")
GONE = (FileNotFoundError, ProcessLookupError)
UNREADABLE = GONE + (PermissionError,)


def process_stat(path):
    # comm can contain spaces, newlines and parentheses, including a closing parenthesis.
    data = path.read_bytes()
    name, rest = data.rsplit(b") ", 1)
    fields = rest.split()
    return {
        "Name": os.fsdecode(name.split(b"(", 1)[1]),
        "State": fields[0].decode("ascii"),
        "ParentProcessId": int(fields[1]),
        "Group": int(fields[2]),
        "Session": int(fields[3]),
        "StartTicks": int(fields[19]),
    }


def processes():
    for path in PROC.iterdir():
        if not path.name.isdigit():
            continue
        try:
            row = process_stat(path / "stat")
        except GONE:
            continue
        if row["State"] not in ("Z", "X"):
            yield dict(row, ProcessId=int(path.name))


def process_room(pid):
    # Only count anonymous resident pages and swap, not mappings shared with the host's other processes.
    sizes = {}
    try:
        for line in (PROC / str(pid) / "status").read_bytes().splitlines():
            key, _, value = line.partition(b":")
            if key in (b"RssAnon", b"VmSwap"):
                sizes[key] = int(value.split()[0]) * 1024
    except UNREADABLE:
        pass
    rss = sizes.get(b"RssAnon", 0)
    return {"WorkingSetSize": rss, "PrivatePageCount": rss + sizes.get(b"VmSwap", 0)}


def qemus():
    # hidepid can make a foreign emulator disappear completely rather than just hiding its argv.
    mounts = (PROC / "self/mountinfo").read_text().splitlines()
    proc = next(line for line in reversed(mounts) if line.split()[4] == "/proc")
    if " - proc " not in proc or re.search(r"\bhidepid=(?!0\b|off\b)", proc):
        raise RuntimeError("The host's full Linux process table is not visible.")
    for row in processes():
        pid = row["ProcessId"]
        path = PROC / str(pid)
        try:
            image = os.path.basename(os.readlink(path / "exe")).removesuffix(" (deleted)")
        except PermissionError:
            # comm is truncated at 15 bytes; the qemu-system- prefix fits.
            image = row["Name"]
        except GONE:
            continue
        if image.startswith("qemu-system-"):
            yield dict(row, Name=image)


def emulator_records():
    for row in qemus():
        path = PROC / str(row["ProcessId"])
        try:
            argv = [os.fsdecode(arg) for arg in (path / "cmdline").read_bytes().split(b"\0")[1:-1]]
        except PermissionError:
            argv = []
        except GONE:
            continue
        avd = None
        options = [row["Name"]]
        for index, word in enumerate(argv):
            if word == "-allow-host-audio":
                options.append(word)
            if word in ("-avd", "-gpu", "-crash-report-mode") and index + 1 < len(argv):
                value = argv[index + 1]
                if word == "-avd":
                    avd = value
                # Only expose complete option tokens to the shared Windows command-line readers.
                if re.fullmatch(r"[a-zA-Z0-9._-]+", value):
                    options.extend((word, value))
        room = process_room(row["ProcessId"])
        try:
            if process_stat(path / "stat")["StartTicks"] != row["StartTicks"]:
                continue
        except GONE:
            continue
        yield dict(row, AvdName=avd, CommandLine=" ".join(options), **room)


def console_reading(port):
    sockets = set()
    for name in ("tcp", "tcp6"):
        table = PROC / "net" / name
        if name == "tcp6" and not table.exists():
            continue
        for line in table.read_bytes().splitlines()[1:]:
            fields = line.split()
            if fields[3] == b"0A" and int(fields[1].split(b":")[1], 16) == port:
                sockets.add(f"socket:[{int(fields[9])}]")
    for row in qemus():
        path = PROC / str(row["ProcessId"])
        try:
            for entry in (path / "fd").iterdir():
                try:
                    if os.readlink(entry) in sockets:
                        break
                except GONE:
                    continue
            else:
                continue
            counts = {}
            for thread in (path / "task").iterdir():
                try:
                    state = process_stat(thread / "stat")["State"]
                except GONE:
                    continue
                counts[state] = counts.get(state, 0) + 1
            if not counts or process_stat(path / "stat")["StartTicks"] != row["StartTicks"]:
                continue
            text = (f"{row['Name']} (process {row['ProcessId']}, start ticks {row['StartTicks']}): "
                    f"{sum(counts.values())} threads, " + ", ".join(f"{key} {counts[key]}" for key in sorted(counts)))
            return {"Serial": f"emulator-{port}", "Suspended": set(counts) <= {"T", "t"}, "Text": text}
        except UNREADABLE:
            continue
    return {"Serial": f"emulator-{port}", "Suspended": False, "Unobservable": True,
            "Text": f"No observable qemu console listener on port {port}."}


def identity(row):
    return f"{row['ProcessId']}-{row['StartTicks']}"


def owned_tree(root, folder):
    rows = {r["ProcessId"]: r for r in processes()}
    if root not in rows or not (folder / f"supervisor-{identity(rows[root])}").exists():
        return []
    children = {}
    for row in rows.values():
        children.setdefault(row["ParentProcessId"], []).append(row)
    tree = [rows[root]]
    for row in tree:
        for child in children.get(row["ProcessId"], []):
            if not (folder / f"detached-{identity(child)}").exists():
                tree.append(child)
    return tree


def end_leaf(root, folder, pid, start):
    # Pin the target before checking its membership and birth time, so PID reuse cannot redirect the signal.
    try:
        with os.fdopen(os.pidfd_open(pid), "rb", buffering=0) as handle:
            if any(row["ProcessId"] == pid and row["StartTicks"] == start for row in owned_tree(root, folder)[1:]):
                signal.pidfd_send_signal(handle.fileno(), signal.SIGKILL)
                if not select.select([handle], [], [], 10)[0]:
                    raise RuntimeError("The kernel did not end the watched call.")
    except GONE:
        pass


if __name__ == "__main__":
    operation = sys.argv[1]
    if operation == "emulators":
        for record in emulator_records():
            print(json.dumps(record))
    elif operation == "room":
        print(json.dumps(process_room(int(sys.argv[2]))))
    elif operation == "console":
        print(json.dumps(console_reading(int(sys.argv[2]))))
    elif operation == "tree":
        for record in owned_tree(int(sys.argv[2]), Path(sys.argv[3])):
            print(json.dumps(record))
    elif operation == "end-leaf":
        end_leaf(int(sys.argv[2]), Path(sys.argv[3]), int(sys.argv[4]), int(sys.argv[5]))
    elif operation == "end-worker-group":
        worker = int(sys.argv[2])
        if worker <= 1 or os.getppid() != worker or os.getsid(worker) != worker or os.getpgid(worker) != worker:
            sys.exit("Refusing to end a non-worker process group.")
        os.killpg(worker, signal.SIGKILL)
    else:
        sys.exit("Unknown Linux process query.")
