"""The attempt's lifecycle of plan 9B (decision 24): the ledger of phases, the abort, and the checkpointer that enforces
the boundary where AndroidWorld writes and reads its records.

Every attempt (one task instance in one trial) passes through `prepared`, `delivering`, `started`, `ended` and
`evaluated`, which `AttemptLedger` appends to the trial's `attempts.jsonl`, flushed and synced. The boundary is
`started`: before it Kestrel cannot have acted, after it it may have. `LifecycleCheckpointer` keeps an exception record
of AndroidWorld's as a retryable exclusion only for an attempt that never started (and, when it reached `delivering`,
whose recovery answered `not-accepted`); every other one becomes a counted failure, so that a resume never runs an
attempt again after Kestrel may have acted.
"""

from __future__ import annotations

import dataclasses
import json
import math
import os
import time
from collections.abc import Callable
from typing import Any

from android_world import checkpointer as checkpointer_lib
from android_world import constants

PHASES = ('prepared', 'delivering', 'started', 'ended', 'evaluated')
LEDGER = 'attempts.jsonl'
ABORT = 'abort.json'

# What recovery (`androidworld attempt-state`) answers about an attempt that stopped at `delivering`.
ACCEPTED = 'accepted'
NOT_ACCEPTED = 'not-accepted'
UNKNOWN = 'unknown'

# The kinds of a counted failure after `started`.
TIMEOUT_AFTER_START = 'timeout-after-start'
CONNECTION_LOST_AFTER_START = 'connection-lost-after-start'
EVALUATOR_EXCEPTION = 'evaluator-exception'
ADAPTER_FAULT_AFTER_START = 'adapter-fault-after-start'
LOST_AFTER_START = 'lost-after-start'

Episode = dict[str, Any]


class RunAbort(BaseException):
  """A safety guard failed (decision 24): the run ends at once, and AndroidWorld's `except Exception` does not catch it."""


class StopAfter(BaseException):
  """The runner's planned stop after its `--stop_after` new instances, for the scheduled cold boot (decision 4): raised as
  the next new instance begins, never after the last one, so that a part whose size is a multiple of `--stop_after` ends
  as done instead of stopping for a cold boot before no task (plan 9B, A91)."""


class KestrelMachineryError(Exception):
  """The bridge could not deliver the goal before `started`; retryable only when recovery answers `not-accepted`."""


@dataclasses.dataclass(frozen=True)
class Entry:
  attempt: str
  task: str
  instance: str
  phase: str
  time: float
  extra: dict[str, Any]


class AttemptLedger:
  """The trial's `attempts.jsonl`: one line per phase of an attempt, appended, flushed and synced before it returns."""

  def __init__(self, folder: str):
    self.path = os.path.join(folder, LEDGER)
    os.makedirs(folder, exist_ok=True)

  def append(self, attempt: str, task: str, instance: str, phase: str, **extra: Any) -> None:
    if phase not in PHASES:
      raise ValueError(f'unknown phase {phase}')
    line = {'attempt': attempt, 'task': task, 'instance': instance, 'phase': phase, 'time': time.time()} | extra
    with open(self.path, 'a', encoding='utf-8', newline='\n') as f:
      f.write(json.dumps(line, sort_keys=True) + '\n')
      f.flush()
      os.fsync(f.fileno())

  def entries(self) -> list[Entry]:
    if not os.path.exists(self.path):
      return []
    out = []
    with open(self.path, encoding='utf-8') as f:
      for raw in f:
        if raw.strip():
          d = json.loads(raw)
          out.append(Entry(d.pop('attempt'), d.pop('task'), d.pop('instance'), d.pop('phase'), d.pop('time'), d))
    return out

  def phases(self, attempt: str) -> list[str]:
    return [e.phase for e in self.entries() if e.attempt == attempt]

  def last(self, attempt: str) -> Entry | None:
    found = [e for e in self.entries() if e.attempt == attempt]
    return found[-1] if found else None

  def attempts(self) -> dict[str, list[Entry]]:
    grouped: dict[str, list[Entry]] = {}
    for entry in self.entries():
      grouped.setdefault(entry.attempt, []).append(entry)
    return grouped

  def of_instance(self, instance: str) -> list[str]:
    """The attempts of [instance], in their order."""
    seen: list[str] = []
    for entry in self.entries():
      if entry.instance == instance and entry.attempt not in seen:
        seen.append(entry.attempt)
    return seen


def started(phases: list[str]) -> bool:
  return any(p in phases for p in ('started', 'ended', 'evaluated'))


def retryable(phases: list[str], recovery: str | None) -> tuple[bool, str]:
  """Whether an attempt's exception record may stay an exclusion (decision 24), with the reason; the one rule that the
  checkpointer and summary.py share."""
  if started(phases):
    return False, 'the attempt started'
  if 'delivering' in phases:
    if recovery == NOT_ACCEPTED:
      return True, 'Kestrel did not accept the goal'
    return False, f'the goal may have reached Kestrel (recovery: {recovery or "none"})'
  return True, 'the attempt never reached Kestrel'


def failure_kind(phases: list[str], fault: str | None) -> str:
  """The kind of a counted failure after `started`: the bridge's own fault, an evaluator's exception after a run that
  ended, or a fault of the adapter."""
  if fault in (TIMEOUT_AFTER_START, CONNECTION_LOST_AFTER_START):
    return fault
  if 'ended' in phases:
    return EVALUATOR_EXCEPTION
  return ADAPTER_FAULT_AFTER_START


def counted_failure(episode: Episode, kind: str, attempt: str) -> Episode:
  """[episode] as a counted failure: no exception, score 0, and what happened in its aux data."""
  failed = dict(episode)
  failed[constants.EpisodeConstants.EXCEPTION_INFO] = None
  failed[constants.EpisodeConstants.IS_SUCCESSFUL] = 0.0
  if isinstance(failed.get(constants.EpisodeConstants.EPISODE_LENGTH), float) and math.isnan(failed[constants.EpisodeConstants.EPISODE_LENGTH]):
    failed[constants.EpisodeConstants.EPISODE_LENGTH] = 0
  failed[constants.EpisodeConstants.AUX_DATA] = {'kestrel_failure': kind, 'attempt': attempt, 'exception': episode.get(constants.EpisodeConstants.EXCEPTION_INFO)}
  return failed


class AttemptContext:
  """The attempt under way, which the runner's instance wrapper begins and the agent and the checkpointer read."""

  def __init__(self, ledger: AttemptLedger, new_id: Callable[[], str]):
    self.ledger = ledger
    self._new_id = new_id
    self.task: str | None = None
    self.instance: str | None = None
    self.attempt: str | None = None
    self.recovery: dict[str, str] = {}
    self.faults: dict[str, str | None] = {}
    self.budgets: dict[str, int] = {}
    # The planned stop (StopAfter's reason) that the checkpointer set after its last new instance, for the next one's begin.
    self.stop: str | None = None

  def begin(self, task: str, instance: str) -> None:
    if self.stop is not None:
      raise StopAfter(self.stop)
    self.task, self.instance, self.attempt = task, instance, None

  def prepared(self) -> str:
    if self.task is None or self.instance is None:
      raise RuntimeError('an attempt was prepared outside an instance')
    self.attempt = self._new_id()
    self.ledger.append(self.attempt, self.task, self.instance, 'prepared')
    return self.attempt

  def phase(self, phase: str, **extra: Any) -> None:
    self.ledger.append(self.attempt, self.task, self.instance, phase, **extra)


class LifecycleCheckpointer(checkpointer_lib.Checkpointer):
  """AndroidWorld's IncrementalCheckpointer with decision 24's rules where records are written and read, and the stop
  after `stop_after` new instances, which the next instance's begin raises (AttemptContext.stop)."""

  def __init__(self, directory: str, context: AttemptContext, stop_after: int | None = None,
               on_saved: Callable[[Episode, str], None] | None = None):
    self._inner = checkpointer_lib.IncrementalCheckpointer(directory)
    self._context = context
    self._stop_after = stop_after
    self._on_saved = on_saved
    self._saved = 0

  def save_episodes(self, task_episodes: list[Episode], task_name: str) -> None:
    episodes = [self._judged(e, task_name) for e in task_episodes]
    self._inner.save_episodes(episodes, task_name)
    attempt = self._context.attempt if self._context.instance == task_name else None
    if attempt is not None:
      self._context.phase('evaluated', score=score(episodes[0]), retryable=episodes[0].get(constants.EpisodeConstants.EXCEPTION_INFO) is not None)
    if self._on_saved is not None:
      self._on_saved(episodes[0], task_name)
    self._saved += 1
    if self._stop_after is not None and self._saved >= self._stop_after:
      self._context.stop = f'{self._saved} new instances'

  def _judged(self, episode: Episode, instance: str) -> Episode:
    if episode.get(constants.EpisodeConstants.EXCEPTION_INFO) is None:
      return episode
    attempt = self._context.attempt if self._context.instance == instance else None
    if attempt is None:
      return episode
    phases = self._context.ledger.phases(attempt)
    keep, _ = retryable(phases, self._context.recovery.get(attempt))
    if keep:
      return episode
    return counted_failure(episode, failure_kind(phases, self._context.faults.get(attempt)), attempt)

  def load(self, fields: list[str] | None = None) -> list[Episode]:
    """AndroidWorld's records, with a counted failure for every instance whose last attempt may have reached Kestrel
    but has no record, so that a resume never runs it again."""
    loaded = self._inner.load(fields=None)
    recorded = {e[constants.EpisodeConstants.TASK_TEMPLATE] + checkpointer_lib.INSTANCE_SEPARATOR + str(e[constants.EpisodeConstants.INSTANCE_ID]) for e in loaded
                if e.get(constants.EpisodeConstants.EXCEPTION_INFO) is None}
    for attempt, entries in self._context.ledger.attempts().items():
      instance = entries[0].instance
      phases = [e.phase for e in entries]
      if instance in recorded or 'evaluated' in phases:
        continue
      keep, _ = retryable(phases, self._context.recovery.get(attempt))
      if keep:
        continue
      task, _, number = instance.rpartition(checkpointer_lib.INSTANCE_SEPARATOR)
      episode = counted_failure({
          constants.EpisodeConstants.GOAL: entries[0].extra.get('goal', ''),
          constants.EpisodeConstants.TASK_TEMPLATE: task,
          constants.EpisodeConstants.INSTANCE_ID: int(number),
          constants.EpisodeConstants.EPISODE_LENGTH: 0,
          constants.EpisodeConstants.RUN_TIME: 0.0,
          constants.EpisodeConstants.EXCEPTION_INFO: None,
      }, LOST_AFTER_START, attempt)
      self._inner.save_episodes([episode], instance)
      self._context.ledger.append(attempt, task, instance, 'evaluated', score=0.0, retryable=False, kind=LOST_AFTER_START)
      loaded.append(episode)
      recorded.add(instance)
    if fields is None:
      return loaded
    return [{f: e.get(f) for f in fields} for e in loaded]


def score(episode: Episode) -> float | None:
  value = episode.get(constants.EpisodeConstants.IS_SUCCESSFUL)
  if value is None or (isinstance(value, float) and math.isnan(value)):
    return None
  return float(value)


def write_abort(folder: str, reason: str, attempt: str | None) -> None:
  with open(os.path.join(folder, ABORT), 'w', encoding='utf-8', newline='\n') as f:
    json.dump({'reason': reason, 'attempt': attempt, 'time': time.time()}, f, sort_keys=True)
    f.write('\n')
