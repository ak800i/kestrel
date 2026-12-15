"""Report exposed cgroup v2 limits for this process, including limits inherited from parents."""

from pathlib import Path


def limits(root, group):
    base = root.resolve()
    current = (base / group.lstrip("/")).resolve()
    seen = False
    while current.is_relative_to(base):
        for key in ("cpu.max", "memory.max"):
            field = current / key
            if field.is_file():
                yield f"/{field.relative_to(base)}={field.read_text().strip()}"
                seen = True
        if current == base:
            break
        current = current.parent
    if not seen:
        yield "No CPU or memory limit file exposed for this cgroup."


if __name__ == "__main__":
    group = next((line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines() if line.startswith("0::")), None)
    if group is None:
        print("No unified cgroup membership; CPU/memory cgroup v2 limits unavailable.")
    else:
        print(*limits(Path("/sys/fs/cgroup"), group), sep="\n")
