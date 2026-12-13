"""Linux process readings for the watchdog and emulator capacity checks. Output is JSON, not ps text."""

from contextlib import ExitStack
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
    # Private anonymous RSS is a lower bound on what closing this process returns to MemAvailable.
    # RssAnon alone includes COW pages still used by a fork. Per mapping, subtract all non-anonymous
    # resident pages from the exclusive pages, and count only VM_ACCOUNT ("ac") private reservations
    # for commit headroom. Neither file cache nor an uncharged/disjoint shared mapping is extra room.
    resident = committed = 0
    private = False
    try:
        with (PROC / str(pid) / "smaps").open("rb") as mappings:
            for line in mappings:
                if re.match(rb"^[0-9a-f]+-[0-9a-f]+ ", line):
                    private = line.split(None, 2)[1].endswith(b"p")
                    sizes = {}
                elif private:
                    key, _, value = line.partition(b":")
                    if key in (b"Size", b"Rss", b"Anonymous", b"Private_Clean", b"Private_Dirty"):
                        sizes[key] = int(value.split()[0])
                    elif key == b"VmFlags":
                        exclusive = sizes[b"Private_Clean"] + sizes[b"Private_Dirty"]
                        resident += max(0, exclusive - (sizes[b"Rss"] - sizes[b"Anonymous"]))
                        if b"ac" in value.split():
                            committed += sizes[b"Size"]
    except UNREADABLE:
        resident = committed = 0
    return {"WorkingSetSize": resident * 1024, "PrivatePageCount": committed * 1024}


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
    visited = {root}
    for row in tree:
        for child in children.get(row["ProcessId"], []):
            if (child["ProcessId"] not in visited and child["StartTicks"] >= row["StartTicks"]
                    and not (folder / f"detached-{identity(child)}").exists()):
                tree.append(child)
                visited.add(child["ProcessId"])
    return tree


def end_leaf(root, folder, pid, start):
    # A process-table snapshot is for display, not authority to signal. Pin every link from
    # the leaf to our still-live supervisor, so even a reused intermediate PID cannot join
    # a foreign process to this tree. Only the pinned leaf descriptor receives a signal.
    try:
        with ExitStack() as handles:
            chain = select.poll()
            seen = set()
            current = pid
            while current > 1 and current not in seen:
                seen.add(current)
                fd = os.pidfd_open(current)
                handles.callback(os.close, fd)
                chain.register(fd, select.POLLIN)
                row = dict(process_stat(PROC / str(current) / "stat"), ProcessId=current)
                if current == pid:
                    leaf = fd
                    if row["StartTicks"] != start:
                        return False
                if (folder / f"detached-{identity(row)}").exists():
                    return False
                if current == root:
                    if len(seen) < 3 or not (folder / f"supervisor-{identity(row)}").exists() or chain.poll(0):
                        return False
                    signal.pidfd_send_signal(leaf, signal.SIGKILL)
                    ended = select.poll()
                    ended.register(leaf, select.POLLIN)
                    if not ended.poll(10000):
                        raise RuntimeError("The kernel did not end the watched call.")
                    return True
                current = row["ParentProcessId"]
    except GONE:
        pass
    return False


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
        print(json.dumps(end_leaf(int(sys.argv[2]), Path(sys.argv[3]), int(sys.argv[4]), int(sys.argv[5]))))
    elif operation == "end-worker-group":
        worker = int(sys.argv[2])
        if worker <= 1 or os.getppid() != worker or os.getsid(worker) != worker or os.getpgid(worker) != worker:
            sys.exit("Refusing to end a non-worker process group.")
        os.killpg(worker, signal.SIGKILL)
    else:
        sys.exit("Unknown Linux process query.")
