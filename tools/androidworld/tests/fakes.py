"""Fakes of the adapter's tests: AndroidWorld's environment and tasks, and a Kestrel behind `:tools:eval`'s bridge, which
keeps its acceptance record durably, fences attempts and records its actions with the device's uptime."""

from __future__ import annotations

import dataclasses
import json
import os
from typing import Any, Callable

from android_world.env import json_action


class FakeEnv:
  def __init__(self, events: list[str] | None = None):
    self.events = events if events is not None else []
    self.interaction_cache = ''
    self.answers: list[str] = []

  def reset(self, go_home: bool = False) -> None:
    self.interaction_cache = ''
    self.events.append('reset')

  def hide_automation_ui(self) -> None:
    self.events.append('hide-automation-ui')

  def execute_action(self, action: json_action.JSONAction) -> None:
    if action.action_type == json_action.ANSWER:
      self.interaction_cache = action.text
      self.answers.append(action.text)

  def close(self) -> None:
    pass


def make_task(name: str, goal: str, events: list[str], *, success: float = 1.0, init_raises: bool = False,
              check_raises: bool = False, complexity: float = 1) -> Any:
  """A task instance as AndroidWorld's suite holds it, whose class name is [name]."""

  def initialize_task(self, env):
    events.append(f'init:{name}')
    if init_raises:
      raise RuntimeError('the task setup failed')

  def is_successful(self, env):
    events.append(f'check:{name}')
    if check_raises:
      raise RuntimeError('the evaluator failed')
    return success

  def tear_down(self, env):
    events.append(f'teardown:{name}')

  cls = type(name, (), {'initialize_task': initialize_task, 'is_successful': is_successful, 'tear_down': tear_down})
  task = cls()
  task.name = name
  task.app_names = ()
  task.goal = goal
  task.complexity = complexity
  task.start_on_home_screen = True
  task.params = {'seed': 30}
  return task


@dataclasses.dataclass
class FakeKestrel:
  """Kestrel on kestrel-aw as the bridge sees it: its durable acceptances, its fences, and its actions by uptime."""

  events: list[str]
  accepted: dict[str, int] = dataclasses.field(default_factory=dict)
  fenced: set[str] = dataclasses.field(default_factory=set)
  actions: list[tuple[str, int, str]] = dataclasses.field(default_factory=list)
  uptime: int = 1000
  quiet: dict[str, int] = dataclasses.field(default_factory=dict)
  readable: bool = True
  commands_since: int = 0

  def tick(self, ms: int = 100) -> int:
    self.uptime += ms
    return self.uptime

  def act(self, attempt: str) -> None:
    outcome = 'dropped' if attempt in self.fenced else 'performed'
    self.actions.append((attempt, self.tick(), outcome))


def finished(attempt: str, answer: str = '', answer_from: str = 'none', claim: str = 'complete') -> dict[str, Any]:
  return {'attempt': attempt, 'phase': 'ended', 'termination': 'FINISHED', 'claim': claim, 'done': claim != 'none',
          'answerFrom': answer_from, 'answer': answer, 'steps': 3, 'credits': 1.0, 'fault': None}


class FakeBridge:
  """The bridge of `:tools:eval`'s `androidworld` commands over [kestrel]; [task] gives each task's ack, line and exit
  code, and [during] runs while a task runs, as Kestrel's delayed actions do."""

  def __init__(self, kestrel: FakeKestrel, task: Callable[[str, str], tuple[str, dict[str, Any] | None, int]] | None = None,
               quiesce_code: int = 0):
    self.kestrel = kestrel
    self.calls: list[list[str]] = []
    self.task = task or (lambda attempt, goal: ('accepted', finished(attempt), 0))
    self.quiesce_code = quiesce_code

  @staticmethod
  def value(arguments: list[str], name: str) -> str:
    return arguments[arguments.index(name) + 1]

  def run(self, arguments, on_line, on_start=lambda pid: None) -> int:
    self.calls.append(arguments)
    action = arguments[1]
    on_start(4242)
    k = self.kestrel
    if action == 'task':
      attempt = self.value(arguments, '--attempt')
      with open(self.value(arguments, '--goal-file'), encoding='utf-8') as f:
        goal = f.read().strip()
      k.events.append(f'deliver:{attempt}')
      ack, line, code = self.task(attempt, goal)
      if ack == 'accepted':
        k.accepted[attempt] = k.tick()
        k.act(attempt)
        on_line(f'ack={ack}')
      elif ack is not None:
        on_line(f'ack={ack}')
      if line is not None:
        with open(self.value(arguments, '--out'), 'w', encoding='utf-8') as f:
          json.dump(line, f)
      return code
    if action == 'attempt-state':
      attempt = self.value(arguments, '--attempt')
      if not k.readable:
        state = 'unknown'
      elif attempt in k.accepted:
        state = 'accepted'
      elif k.commands_since == 0:
        state = 'not-accepted'
      else:
        state = 'unknown'
      on_line(f'attempt={attempt} state={state}')
      return 0
    if action == 'quiesce':
      attempt = self.value(arguments, '--attempt')
      k.fenced.add(attempt)
      k.events.append(f'quiet:{attempt}')
      if self.quiesce_code != 0:
        on_line('ABORT: the run did not become quiet within 90 s')
        return self.quiesce_code
      k.quiet[attempt] = k.tick()
      on_line(f'attempt={attempt} quiet=yes uptimeMs={k.quiet[attempt]}')
      return 0
    raise AssertionError(f'unexpected bridge call {arguments}')


def ledger(folder: str) -> list[tuple[str, str]]:
  path = os.path.join(folder, 'attempts.jsonl')
  if not os.path.exists(path):
    return []
  with open(path, encoding='utf-8') as f:
    return [(json.loads(l)['attempt'], json.loads(l)['phase']) for l in f if l.strip()]
