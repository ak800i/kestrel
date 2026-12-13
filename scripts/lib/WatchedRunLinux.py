"""Own a Linux watched process without privileges, a writable cgroup, shell command strings or a daemon."""

import ctypes
from contextlib import ExitStack
import json
import os
from pathlib import Path
import select
import signal
import subprocess
import sys
import time

from WatchedRunProc import PROC, process_stat


def subreaper():
    # Orphaned grandchildren are reparented to this process rather than init, even if they called setsid.
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
        raise OSError(ctypes.get_errno(), "Cannot become the watched run's subreaper.")


def register(folder, kind):
    if folder:
        ticks = process_stat(PROC / "self/stat")["StartTicks"]
        (folder / f"{kind}-{os.getpid()}-{ticks}").touch(exist_ok=False)


def start_session():
    if os.getsid(0) != os.getpid():
        os.setsid()


def exit_code(status):
    return 128 - status if status < 0 else status


def direct_children():
    return map(int, (PROC / f"self/task/{os.getpid()}/children").read_text().split())


def end_owned(worker, folder, killed):
    # The worker is an unreaped session leader, so this group ID still belongs to this run.
    try:
        os.killpg(worker.pid, signal.SIGKILL)
        killed.append(f"process group {worker.pid}")
    except ProcessLookupError:
        pass
    worker.wait(timeout=5)
    # A descendant that changed groups or daemonized is (or becomes) our child. Kill only direct,
    # unreaped children, whose PID cannot be reused until we wait for them. Reaping a child may
    # expose more children. Registered emulator relays and their subreapers are explicitly outside.
    deadline = time.monotonic() + 5
    while True:
        remaining = False
        for child in direct_children():
            if os.waitpid(child, os.WNOHANG)[0]:
                remaining = True
                continue
            row = process_stat(PROC / str(child) / "stat")
            if (folder / f"detached-{child}-{row['StartTicks']}").exists():
                continue
            os.kill(child, signal.SIGKILL)
            member = f"{row['Name']} ({child})"
            if member not in killed:
                killed.append(member)
            remaining = True
        if not remaining:
            return
        if time.monotonic() > deadline:
            raise RuntimeError("The kernel did not end all of the watched processes.")
        time.sleep(0.02)


def supervise(parent, grace, argv):
    log = Path(os.environ["KESTREL_WATCH_LOG"])
    folder = Path(str(log) + ".watch")
    with log.open("xb", buffering=0) as output:
        os.dup2(output.fileno(), 1)
        os.dup2(output.fileno(), 2)
    start_session()
    subreaper()
    register(folder, "supervisor")
    # Verify the original parent relationship *after* obtaining a stable handle to its PID.
    try:
        parent_fd = os.pidfd_open(parent)
    except ProcessLookupError:
        return 1
    with os.fdopen(parent_fd, "rb", buffering=0) as owner:
        if os.getppid() != parent:
            return 1
        worker = subprocess.Popen([*argv, "-WatchdogId", str(os.getpid())], start_new_session=True,
                                  stdin=subprocess.DEVNULL)
        released = False
        try:
            poll = select.poll()
            poll.register(owner, select.POLLIN)
            child_fd = os.pidfd_open(worker.pid)
            with os.fdopen(child_fd, "rb", buffering=0) as child:
                poll.register(child, select.POLLIN)
                orphan_deadline = None
                next_reap = time.monotonic() + 1
                while True:
                    if (folder / "force").exists():
                        return 1
                    if orphan_deadline is not None and time.monotonic() >= orphan_deadline:
                        print("Kestrel's watchdog: the run exceeded the grace period after its watchdog ended.", flush=True)
                        return 1
                    if time.monotonic() >= next_reap:
                        for adopted in direct_children():
                            if adopted != worker.pid:
                                os.waitpid(adopted, os.WNOHANG)
                        next_reap = time.monotonic() + 1
                    for fd, _ in poll.poll(50):
                        if fd == child.fileno():
                            # Keep the zombie (and its group ID) pinned through forced cleanup. A
                            # normally completed run releases the daemons that its build started.
                            result = os.waitid(os.P_PID, worker.pid, os.WEXITED | os.WNOWAIT)
                            if result.si_code == os.CLD_EXITED and (folder / "released").exists():
                                released = True
                                return worker.wait()
                            return (result.si_status or 1) if result.si_code == os.CLD_EXITED else 128 + result.si_status
                        if fd == owner.fileno():
                            poll.unregister(owner)
                            orphan_deadline = time.monotonic() + grace
                            (folder / "stop").write_text("its watchdog has ended\n")
        finally:
            report = {"Orderly": released, "Killed": [], "Error": None}
            try:
                if not released:
                    end_owned(worker, folder, report["Killed"])
            except Exception as error:
                report["Error"] = f"Linux containment failed: {type(error).__name__}"
                raise
            finally:
                (folder / "cleanup.json").write_text(json.dumps(report) + "\n")


def emulator_monitor(status, folder, argv):
    # This process is reparented before the caller returns. It protects the emulator's subtree
    # (including a qemu forked by the launcher) and relays the launcher's true exit status.
    subreaper()
    register(folder, "detached")
    env = os.environ.copy()
    env.pop("KESTREL_WATCH_LOG", None)
    env.pop("KESTREL_ALERT_DIR", None)
    with open(os.devnull, "r+b", buffering=0) as null:
        for fd in (0, 1, 2):
            os.dup2(null.fileno(), fd)
    with os.fdopen(status, "w", buffering=1) as reply, ExitStack() as streams:
        try:
            directory = env.pop("KESTREL_EMULATOR_EVIDENCE", None)
            output = None
            if directory:
                path = Path(directory) / f"emulator-{os.getpid()}.log"
                output = streams.enter_context(path.open("xb", buffering=0))
            program = subprocess.Popen(argv, env=env, stdout=output, stderr=output)
        except OSError as error:
            reply.write(f"error {error.errno}\n")
            return
        reply.write(f"started {program.pid}\n")
        code = exit_code(program.wait())
        if output:
            output.write(f"\nemulatorExit={code}\n".encode())
        try:
            reply.write(f"{code}\n")
        except BrokenPipeError:
            pass
    while True:
        try:
            os.wait()
        except ChildProcessError:
            return


def detach(argv):
    start_session()
    log = os.environ.get("KESTREL_WATCH_LOG")
    folder = Path(log + ".watch") if log else None
    if folder and not folder.is_dir():
        folder = None
    register(folder, "detached")
    reader, writer = os.pipe()
    middle = os.fork()
    if middle == 0:
        os.close(reader)
        if os.fork() == 0:
            try:
                emulator_monitor(writer, folder, argv)
            finally:
                os._exit(0)
        os._exit(0)
    os.close(writer)
    os.waitpid(middle, 0)
    with os.fdopen(reader) as reply:
        ready = reply.readline().strip()
        print(ready, flush=True)
        if not ready.startswith("started "):
            return 1
        # No inherited descriptor to the caller's console or build log remains open for the emulator's lifetime.
        with open(os.devnull, "r+b", buffering=0) as null:
            for fd in (0, 1, 2):
                os.dup2(null.fileno(), fd)
        return int(reply.readline() or "1")


if __name__ == "__main__":
    if sys.argv[1] == "supervise":
        sys.exit(supervise(int(sys.argv[2]), int(sys.argv[3]), sys.argv[4:]))
    if sys.argv[1] == "detach":
        sys.exit(detach(sys.argv[2:]))
    sys.exit("Unknown Linux process operation.")
