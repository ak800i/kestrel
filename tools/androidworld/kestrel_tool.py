"""The bridge from the adapter to Kestrel (plan 9B, decisions 3 and 24): `:tools:eval`'s `androidworld` commands, run as
child processes. The adapter never talks to Kestrel's hooks itself; `:tools:eval` is their one client.

`KestrelTool.run_task` writes the ledger's `delivering` before it starts the bridge, `started` as soon as the bridge
reports Kestrel's acknowledgment, and returns the bridge's task line. Its outcomes before `started` raise
`KestrelMachineryError` once recovery's answer is recorded; an abort of the bridge (exit code 21) raises `RunAbort`.
"""

from __future__ import annotations

import dataclasses
import json
import os
import subprocess
import sys
from collections.abc import Callable
from typing import Any, Protocol

import psutil

import lifecycle

EXIT_ABORT = 21
ACK = 'ack='


class Bridge(Protocol):
  """Runs one `androidworld` command of `:tools:eval`; [on_line] sees each line of its output as it comes."""

  def run(self, arguments: list[str], on_line: Callable[[str], None], on_start: Callable[[int], None] = lambda pid: None) -> int: ...


@dataclasses.dataclass
class ProcessBridge:
  """`:tools:eval` through its installed command line (`KESTREL_EVAL_COMMAND`, JSON, which scripts\\androidworld.ps1 sets
  from Get-EvalToolCommand), in the repository's folder, with the environment variables that the JSON names on top of
  the runner's own: android_env's AdbController deletes ANDROID_HOME from the runner's environment, and the tool needs
  it. Each command runs in a process group of its own, whose root's ID is the attempt's bridge job (R3-2)."""

  command: list[str]
  folder: str
  environment: dict[str, str]

  @staticmethod
  def from_environment() -> 'ProcessBridge':
    command = json.loads(os.environ['KESTREL_EVAL_COMMAND'])
    return ProcessBridge(command['command'], command['folder'], command['environment'])

  def run(self, arguments, on_line, on_start=lambda pid: None) -> int:
    flags = subprocess.CREATE_NEW_PROCESS_GROUP if sys.platform == 'win32' else 0
    environment = dict(os.environ) | self.environment
    with subprocess.Popen(self.command + arguments, cwd=self.folder, env=environment, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                          encoding='utf-8', errors='replace', creationflags=flags, start_new_session=sys.platform != 'win32') as process:
      on_start(process.pid)
      assert process.stdout is not None
      for line in process.stdout:
        on_line(line.rstrip('\n'))
      return process.wait()


class KestrelTool:
  """The trial's `androidworld` commands on kestrel-aw for one trial folder."""

  def __init__(self, bridge: Bridge, serial: str, trial: str, context: lifecycle.AttemptContext, echo: Callable[[str], None] = print):
    self._bridge = bridge
    self._serial = serial
    self._trial = trial
    self._context = context
    self._echo = echo
    self.jobs: dict[str, int] = {}

  def _base(self, action: str) -> list[str]:
    return ['androidworld', action, '--device', self._serial, '--trial', self._trial]

  def run_task(self, goal: str, budget: int, attempt: str) -> dict[str, Any]:
    """One task (decision 3): the bridge's task line, or `KestrelMachineryError` before `started`, or `RunAbort`."""
    work = os.path.join(self._trial, 'work')
    os.makedirs(work, exist_ok=True)
    goal_file = os.path.join(work, f'{attempt}.goal.txt')
    out_file = os.path.join(work, f'{attempt}.line.json')
    with open(goal_file, 'w', encoding='utf-8', newline='\n') as f:
      f.write(goal + '\n')
    if os.path.exists(out_file):
      os.remove(out_file)
    ack: list[str] = []

    def on_line(line: str) -> None:
      if line.startswith(ACK):
        ack.append(line[len(ACK):].strip())
        if ack[-1] == lifecycle.ACCEPTED:
          self._context.phase('started', bridgeJob=self.jobs.get(attempt))
      else:
        self._echo(line)

    self._context.phase('delivering', goal=goal, budget=budget)
    arguments = self._base('task') + ['--goal-file', goal_file, '--budget', str(budget), '--attempt', attempt, '--out', out_file]
    code = self._bridge.run(arguments, on_line, lambda pid: self.jobs.__setitem__(attempt, pid))
    if code == EXIT_ABORT:
      raise lifecycle.RunAbort(f'the bridge aborted the attempt {attempt}')
    accepted = lifecycle.ACCEPTED in ack
    line = _read(out_file)
    if accepted:
      if line is None:
        line = {'attempt': attempt, 'phase': 'started', 'done': False, 'claim': 'none', 'fault': lifecycle.ADAPTER_FAULT_AFTER_START}
      self._context.faults[attempt] = line.get('fault')
      return line
    answer = self.attempt_state(attempt)
    self._context.recovery[attempt] = answer
    if answer == lifecycle.ACCEPTED:
      self._context.phase('started', recovered=True)
      line = {'attempt': attempt, 'phase': 'started', 'done': False, 'claim': 'none', 'fault': lifecycle.CONNECTION_LOST_AFTER_START}
      self._context.faults[attempt] = line['fault']
      return line
    raise lifecycle.KestrelMachineryError(f'the goal of {attempt} was not delivered (ack {ack[-1] if ack else "none"}, exit code {code}, recovery {answer})')

  def attempt_state(self, attempt: str) -> str:
    """Recovery's question (decision 24): `accepted`, `not-accepted` or `unknown`; a bridge that fails answers unknown."""
    answers: list[str] = []

    def on_line(line: str) -> None:
      for part in line.split():
        if part.startswith('state='):
          answers.append(part[len('state='):])

    code = self._bridge.run(self._base('attempt-state') + ['--attempt', attempt], on_line)
    if code == 0 and answers and answers[-1] in (lifecycle.ACCEPTED, lifecycle.NOT_ACCEPTED, lifecycle.UNKNOWN):
      return answers[-1]
    return lifecycle.UNKNOWN

  def quiesce(self, attempt: str) -> int:
    """Decision 24's quiescence (R3-2); the quiet time, the device's uptime. A failure raises `RunAbort`."""
    found: list[int] = []

    def on_line(line: str) -> None:
      for part in line.split():
        if part.startswith('uptimeMs='):
          found.append(int(part[len('uptimeMs='):]))
      self._echo(line)

    arguments = self._base('quiesce') + ['--attempt', attempt]
    job = self.live_job(attempt)
    if job is not None:
      arguments += ['--bridge-job', str(job)]
    code = self._bridge.run(arguments, on_line)
    if code != 0 or not found:
      raise lifecycle.RunAbort(f'the attempt {attempt} could not be quiesced (exit code {code})')
    return found[-1]


  def live_job(self, attempt: str) -> int | None:
    """The attempt's bridge process while it still runs (R3-2): the job that this process started, or the one that the
    ledger's `started` names, and only when that process is `:tools:eval` with this attempt, so that a process ID that
    Windows gave to another program since is never ended."""
    pid = self.jobs.get(attempt)
    if pid is None:
      for entry in self._context.ledger.entries():
        if entry.attempt == attempt and entry.extra.get('bridgeJob'):
          pid = entry.extra['bridgeJob']
    if pid is None:
      return None
    try:
      command = ' '.join(psutil.Process(pid).cmdline())
    except psutil.Error:
      return None
    return pid if 'dev.kestrel.eval.MainKt' in command and attempt in command else None


def _read(path: str) -> dict[str, Any] | None:
  try:
    with open(path, encoding='utf-8') as f:
      return json.load(f)
  except (OSError, ValueError):
    return None
