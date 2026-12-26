"""The state of an accessibility service on a device (plan 9B, Task 6), by the one rule that ConvertFrom-AccessibilityDump
and Test-ServiceRecordBound in scripts\\lib\\Kestrel.ps1 and ManagedService in app\\src\\debug follow, tested with the same
sample dumps (app\\src\\testDebug\\resources\\accessibility-dumps).

AOSP's AccessibilityUserState.dump prints a block 'User state[' for each user, which starts with 'attributes:{id=<user>,'
and has the lines 'Enabled services:{...}', 'Binding services:{...}' and 'Crashed services:{...}', each with every
component's full name in braces. Only the block of the user that the line 'currentUserId=<user>' names counts, or the
first block when that line is missing. 'Bound services:{...}' names only the services' labels, so whether a service is
bound comes from 'dumpsys activity services <component>', whose record runs in a process ('app=ProcessRecord{').
"""

from __future__ import annotations

import dataclasses
import re


@dataclasses.dataclass(frozen=True)
class State:
  enabled: bool
  binding: bool
  crashed: bool
  bound: bool = False

  @property
  def connected(self) -> bool:
    return self.enabled and self.bound and not (self.binding or self.crashed)

  def __str__(self) -> str:
    return f'enabled={self.enabled} binding={self.binding} crashed={self.crashed} bound={self.bound}'


def from_dump(dump: str, component: str) -> State | None:
  """The state that `dumpsys accessibility` gives [component], without `bound`; None when it has no block to read."""
  lines = dump.splitlines()
  current = next((m.group(1) for m in (re.match(r'^\s*currentUserId=(\d+)\s*$', line) for line in lines) if m), None)
  blocks: list[list[str]] = []
  for line in lines:
    if re.match(r'^\s*User state\[', line):
      blocks.append([])
    elif blocks:
      blocks[-1].append(line.strip())
  block = next((b for b in blocks if current is None or (b and re.match(rf'^attributes:\{{id={current},', b[0]))), None)
  if block is None:
    return None

  def listed(name: str) -> bool:
    return any(line.startswith(f'{name} services:{{') and f'{{{component}}}' in line for line in block)

  return State(listed('Enabled'), listed('Binding'), listed('Crashed'))


def record_bound(dump: str) -> bool:
  """Whether `dumpsys activity services <component>` shows the service running in a process."""
  return re.search(r'\bapp=ProcessRecord\{', dump) is not None
