"""The per-task scoreboard of AndroidWorld (plan 9B, the owner's rule of 23 December 2026): `scoreboard.py --results
<folder> --root <repository> --out <file> [--head <commit>] [--configuration a|b] [--model <id>]`.

No full run of the 116 tasks starts until the evidence says that Kestrel beats Coati. The scoreboard reads every trial
under the results folder, full, targeted and of named tasks, of one configuration and model only, and gives each task of
the suite its evidence: the trials at the commits that behave as HEAD does (fresh), or else the newest trials at the
commits that behave as the newest one does (stale), with their pass rate. A commit behaves as another when no commit
between them changes a path that changes a run (`changes_behaviour`); a commit that git does not know behaves as nothing
else. From the rates it projects the score, decides whether a full run may start (THRESHOLD, with no stale or unmeasured
task), lists the failing tasks by the cause of their newest record in `causes.jsonl`, and orders the stale and unmeasured
tasks quickest first, by their median measured time, which is the most tasks that a targeted run measures again per
minute. It writes task names, numbers, commits and trial folders only.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import statistics
import subprocess
import sys
from dataclasses import dataclass
from typing import Any, Callable

import causes
import lifecycle
import summary

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
INVENTORY = os.path.join(HERE, 'fingerprint-inventory.json')
TASKS = 'tasks.jsonl'
MANIFEST = 'manifest.json'
THRESHOLD = 88.0
NO_CAUSE = 'no cause recorded'

# The files of the harness that a run executes beyond decision 21's fingerprint inventory: the scripts that a run
# dot-sources or calls (the build, the eval tool's wrapper and every library), and the eval tool's sources, whose built
# jars the inventory names. The tools that read a trial only after it ended change no run.
RUN_SCRIPTS = ('scripts/lib/**', 'scripts/androidworld.ps1', 'scripts/eval.ps1', 'scripts/install.ps1', 'scripts/gradle.ps1',
               'tools/eval/src/main/**', 'tools/eval/build.gradle.kts')
AFTER_RUN = ('tools/androidworld/summary.py', 'tools/androidworld/causes.py', 'tools/androidworld/compare.py',
             'tools/androidworld/scoreboard.py')
BUILT = 'tools/eval/build/'


def _pattern(glob: str) -> re.Pattern[str]:
  """A git-style glob: `**` matches across folders, `*` within one."""
  parts = re.split(r'(\*\*/?|\*|\?)', glob)
  text = ''.join('.*' if p in ('**', '**/') else '[^/]*' if p == '*' else '[^/]' if p == '?' else re.escape(p) for p in parts)
  return re.compile(text + r'\Z')


def _harness() -> list[re.Pattern[str]]:
  with open(INVENTORY, encoding='utf-8') as f:
    files = [g for g in json.load(f)['files'] if not g.startswith(BUILT)]
  return [_pattern(g) for g in files + list(RUN_SCRIPTS)]


HARNESS = _harness()
AFTER = [_pattern(g) for g in AFTER_RUN]


def changes_behaviour(path: str, neutral: bool) -> bool:
  """Whether a change of `path` can change a run's outcome: a file of the harness, or a file of Kestrel's build, which is
  every path that .gitattributes does not mark kestrel-neutral (the one definition that the build's dirty flag reads)
  but the scripts, which build nothing into the APK. In doubt, such as .gitattributes or CI, it does."""
  if any(p.match(path) for p in AFTER):
    return False
  if any(p.match(path) for p in HARNESS):
    return True
  return not neutral and not path.startswith('scripts/')


class History:
  """The repository's commits, of which `same` says whether two behave alike (cached by pair)."""

  def __init__(self, root: str):
    self.root = root
    self._same: dict[frozenset[str], bool] = {}

  def _git(self, *arguments: str, stdin: str | None = None) -> str | None:
    done = subprocess.run(['git', '-C', self.root, *arguments], input=stdin, capture_output=True, text=True, encoding='utf-8', check=False)
    return done.stdout if done.returncode == 0 else None

  def resolve(self, revision: str) -> str | None:
    out = self._git('rev-parse', '--verify', '--quiet', f'{revision}^{{commit}}')
    return out.strip() if out else None

  def _neutral(self, paths: list[str]) -> set[str]:
    out = self._git('check-attr', '-z', '--stdin', 'kestrel-neutral', stdin='\0'.join(paths) + '\0') or ''
    fields = out.split('\0')
    return {fields[i] for i in range(0, len(fields) - 2, 3) if fields[i + 2] == 'set'}

  def same(self, a: str, b: str) -> bool:
    """Whether no commit on either side between `a` and `b`, merges against each parent, changes a path that changes a
    run; false when git knows either of them not."""
    key = frozenset((a, b))
    if key not in self._same:
      self._same[key] = self._compare(a, b)
    return self._same[key]

  def _compare(self, a: str, b: str) -> bool:
    first, second = self.resolve(a), self.resolve(b)
    if first is None or second is None:
      return False
    if first == second:
      return True
    out = self._git('log', '-m', '--no-renames', '--format=', '--name-only', f'{first}...{second}')
    if out is None:
      return False
    paths = sorted({line for line in out.splitlines() if line.strip()})
    if not paths:
      return True
    neutral = self._neutral(paths)
    return not any(changes_behaviour(p, p in neutral) for p in paths)


@dataclass(frozen=True)
class Outcome:
  trial: str
  task: str
  score: float
  commit: str
  apk: str | None
  time: float
  seconds: float | None


@dataclass
class Evidence:
  outcomes: list[Outcome]
  causes: dict[str, tuple[float, str, str]]  # task: (the trial's time, the cause's id, the trial)
  reset: float  # the median time from one task's score to the next one's start, over every trial


def _lines(path: str) -> list[dict[str, Any]]:
  if not os.path.exists(path):
    return []
  with open(path, encoding='utf-8') as f:
    return [json.loads(line) for line in f if line.strip()]


def trial_folders(results: str) -> list[str]:
  """The folders of trials under `results`: a run's folder or each trial folder of a run of named tasks, which hold a
  manifest and a `tasks.jsonl`."""
  found = []
  for top in sorted(e.path for e in os.scandir(results) if e.is_dir()):
    for folder in [top] + sorted(e.path for e in os.scandir(top) if e.is_dir()):
      if os.path.exists(os.path.join(folder, MANIFEST)) and os.path.exists(os.path.join(folder, TASKS)):
        found.append(folder)
  return found


def _times(ledger: list[dict[str, Any]]) -> tuple[dict[str, float], list[float]]:
  """Each evaluated attempt's own time, from its start to its score, and the trial's resets, from one attempt's score to
  the next one's start, which hold AndroidWorld's reset of the next task and, between two batches, a cold boot."""
  prepared = {e['attempt']: e['time'] for e in ledger if e.get('phase') == 'prepared'}
  ends = sorted((e['time'], e['attempt']) for e in ledger if e.get('phase') == 'evaluated')
  own = {attempt: time - prepared[attempt] for time, attempt in ends if attempt in prepared}
  resets = [prepared[b] - t for (t, _), (_, b) in zip(ends, ends[1:]) if b in prepared]
  return own, resets


def load(results: str, configuration: str, model: str | None) -> Evidence:
  """The outcomes and causes of the trials under `results` of `configuration` and `model` (None: the default model)."""
  outcomes: list[Outcome] = []
  found_causes: dict[str, tuple[float, str, str]] = {}
  resets: list[float] = []
  for folder in trial_folders(results):
    with open(os.path.join(folder, MANIFEST), encoding='utf-8') as f:
      kestrel = json.load(f).get('kestrel') or {}
    if kestrel.get('configuration') != configuration or (kestrel.get('model') or None) != (model or None) or not kestrel.get('commit'):
      continue
    name = os.path.relpath(folder, results).replace(os.sep, '/')
    ledger = _lines(os.path.join(folder, lifecycle.LEDGER))
    evaluated = {e['attempt']: e['time'] for e in ledger if e.get('phase') == 'evaluated'}
    seconds, between = _times(ledger)
    resets += between
    fallback = os.path.getmtime(os.path.join(folder, TASKS))
    last: dict[str, dict[str, Any]] = {}
    for line in _lines(os.path.join(folder, TASKS)):
      if isinstance(line.get('score'), (int, float)) and not line.get('retryable') and line.get('task'):
        last[line.get('instance') or line['task']] = line
    for line in last.values():
      attempt = line.get('attempt')
      outcomes.append(Outcome(name, line['task'], float(line['score']), kestrel['commit'], kestrel.get('apkSha256'),
                              evaluated.get(attempt, fallback), seconds.get(attempt)))
    trial_time = max(evaluated.values(), default=fallback)
    for record in _lines(os.path.join(folder, causes.FILE)):
      task, cause = record.get('task'), record.get('id')
      if task and cause and (task not in found_causes or found_causes[task][0] < trial_time):
        found_causes[task] = (trial_time, cause, name)
  return Evidence(outcomes, found_causes, statistics.median(resets) if resets else 0.0)


def board(tasks: list[str], evidence: Evidence, head: str, same: Callable[[str, str], bool]) -> dict[str, Any]:
  """The scoreboard of `tasks` at `head` from `evidence`, by the rule `same` of commits that behave alike."""
  by_task: dict[str, list[Outcome]] = {}
  for outcome in evidence.outcomes:
    by_task.setdefault(outcome.task, []).append(outcome)
  rows = []
  for task in tasks:
    found = by_task.get(task, [])
    medians = [o.seconds for o in found if o.seconds is not None]
    # A task's time: the median of its own times, and the median reset, which leaves out the cold boots between batches.
    row: dict[str, Any] = {'task': task, 'seconds': statistics.median(medians) + evidence.reset if medians else None}
    if not found:
      rows.append(row | {'state': 'unmeasured', 'rate': None, 'trials': 0, 'passes': 0, 'commit': None})
      continue
    group = [o for o in found if same(o.commit, head)]
    state = 'fresh'
    if not group:
      newest = max(found, key=lambda o: o.time)
      group = [o for o in found if same(o.commit, newest.commit)]
      state = 'stale'
    newest = max(group, key=lambda o: o.time)
    rows.append(row | {
        'state': state,
        'rate': statistics.mean(o.score for o in group),
        'trials': len(group),
        'passes': sum(1 for o in group if o.score >= 1.0),
        'commit': newest.commit,
        'apk': newest.apk,
        'measured': newest.time,
        'trialFolders': sorted({o.trial for o in group}),
    })
  measured = [r['seconds'] for r in rows if r['seconds'] is not None]
  typical = statistics.median(measured) if measured else None
  fresh = [r for r in rows if r['state'] == 'fresh']
  stale = [r for r in rows if r['state'] == 'stale']
  unmeasured = [r for r in rows if r['state'] == 'unmeasured']
  total = len(rows)
  fresh_only = 100.0 * sum(r['rate'] for r in fresh) / total if total else 0.0
  with_stale = 100.0 * sum(r['rate'] for r in fresh + stale) / total if total else 0.0
  allowed = not stale and not unmeasured and fresh_only >= THRESHOLD
  failing: dict[str, list[str]] = {}
  for r in fresh + stale:
    if r['rate'] < 1.0:
      cause = evidence.causes.get(r['task'], (0.0, NO_CAUSE, None))[1]
      failing.setdefault(cause, []).append(r['task'])
  remeasure = []
  for r in stale + unmeasured:
    seconds = r['seconds'] if r['seconds'] is not None else typical
    remeasure.append({'task': r['task'], 'state': r['state'], 'seconds': seconds, 'estimated': r['seconds'] is None,
                      'tasksPerMinute': 60.0 / seconds if seconds else None, 'lastRate': r['rate'], 'lastCommit': r['commit']})
  remeasure.sort(key=lambda r: (r['seconds'] is None, r['seconds'] or 0.0, r['task']))
  return {
      'head': head,
      'counts': {'tasks': total, 'fresh': len(fresh), 'stale': len(stale), 'unmeasured': len(unmeasured),
                 'unknown': len(stale) + len(unmeasured)},
      'projection': {'freshOnly': fresh_only, 'withStale': with_stale},
      'gate': {'threshold': THRESHOLD, 'coati': summary.COATI, 'fullRun': allowed},
      'tasks': rows,
      'stale': [{'task': r['task'], 'rate': r['rate'], 'trials': r['trials'], 'commit': r['commit']} for r in stale],
      'unmeasured': [r['task'] for r in unmeasured],
      'failingByCause': {cause: sorted(names) for cause, names in sorted(failing.items())},
      'remeasure': remeasure,
      'remeasureMinutes': sum(r['seconds'] or 0.0 for r in remeasure) / 60.0,
  }


def report(result: dict[str, Any]) -> list[str]:
  """The console's summary: numbers and task names only."""
  counts, projection = result['counts'], result['projection']
  model = result.get('model') or 'the default model'
  out = [
      f'The scoreboard of configuration {result.get("configuration")} with {model} at {result["head"][:12]}: {counts["tasks"]} tasks, '
      f'{counts["fresh"]} measured at HEAD, {counts["stale"]} stale, {counts["unmeasured"]} never measured.',
      f'Projected: {projection["freshOnly"]:.1f} % from the tasks measured at HEAD (the others as failed); '
      f'{projection["withStale"]:.1f} % with the stale ones at their last rate. Coati: {result["gate"]["coati"]} %.',
  ]
  if result['gate']['fullRun']:
    out.append(f'A full run may start: {projection["freshOnly"]:.1f} % at HEAD, at least {THRESHOLD:.0f} %, with no unknown task.')
  else:
    out.append(f'No full run yet: it needs at least {THRESHOLD:.0f} % at HEAD with no unknown task ({counts["unknown"]} unknown).')
  if result['failingByCause']:
    out.append('Still failing, by the cause of their newest record:')
    for cause, names in sorted(result['failingByCause'].items(), key=lambda item: -len(item[1])):
      out.append(f'  {cause} ({len(names)}): {", ".join(names)}')
  if result['remeasure']:
    out.append(f'Measure again next, quickest first: {len(result["remeasure"])} tasks, about {result["remeasureMinutes"]:.0f} minutes.')
    for r in result['remeasure']:
      seconds = '?' if r['seconds'] is None else f'{r["seconds"]:.0f} s{" (typical)" if r["estimated"] else ""}'
      last = 'never measured' if r['state'] == 'unmeasured' else f'last rate {r["lastRate"]:.2f} at {r["lastCommit"][:8]}'
      out.append(f'  {r["task"]:<45} {seconds:<16} {last}')
  return out


def suite_tasks() -> list[str]:
  from android_world import registry  # pylint: disable=import-outside-toplevel
  return sorted(registry.TaskRegistry().get_registry(registry.TaskRegistry.ANDROID_WORLD_FAMILY))


def main(argv: list[str]) -> int:
  parser = argparse.ArgumentParser(description="The per-task scoreboard of AndroidWorld's trials (plan 9B).")
  parser.add_argument('--results', required=True)
  parser.add_argument('--root', default=ROOT)
  parser.add_argument('--head', default='HEAD')
  parser.add_argument('--configuration', default='b', choices=('a', 'b'))
  parser.add_argument('--model')
  parser.add_argument('--out', required=True)
  args = parser.parse_args(argv)
  history = History(args.root)
  head = history.resolve(args.head)
  if head is None:
    print(f'REFUSED: git does not know the commit {args.head} in {args.root}')
    return 2
  result = board(suite_tasks(), load(args.results, args.configuration, args.model), head, history.same)
  result |= {'configuration': args.configuration, 'model': args.model, 'results': os.path.abspath(args.results)}
  os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
  with open(args.out, 'w', encoding='utf-8', newline='\n') as f:
    json.dump(result, f, indent=1)
    f.write('\n')
  print('\n'.join(report(result)))
  print(f'The scoreboard is in {args.out}.')
  return 0


if __name__ == '__main__':
  sys.exit(main(sys.argv[1:]))
