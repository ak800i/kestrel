"""The records of each failure's root cause (plan 9B, Task 9, decision 19).

Each failed instance of a trial (score below 1) has one record in `causes.jsonl` beside the trial's `tasks.jsonl`: `task`,
`instance`, `trial`, `class` (one of CLASSES), `layer` (Kestrel's module and part), `cause` (one sentence in general
words: what Kestrel did and what it should have done, on any phone), `evidence` (the transcript's steps and the
evaluator's reason), `generalCase` (the same cause on the owner's phone) and `reviewed` (true after the second reading).
A cause found in several instances is one cause, the same sentence, in several records.

`causes.py check <causes.jsonl | trial folder>...` refuses a record without one of these fields, with a blank class, layer,
cause or general case, or with an unknown class; `causes.py count <...>...` prints the counts by class and by cause, per
trial and in total.
"""

from __future__ import annotations

import json
import os
import sys
from typing import Any

# Decision 19's classes, and the tool gap (a capability that Kestrel's tools lack), which Task 9 adds (amendment A50).
CLASSES = (
    'perception', 'action', 'planning', 'memory', 'verification', 'limits', 'safety', 'model', 'adapter', 'androidworld',
    'tool-gap',
)
FIELDS = ('task', 'instance', 'trial', 'class', 'layer', 'cause', 'evidence', 'generalCase', 'reviewed')
TEXTS = ('task', 'instance', 'trial', 'class', 'layer', 'cause', 'evidence', 'generalCase')
FILE = 'causes.jsonl'


class Refused(Exception):
  """Records that `check` refuses."""


def path_of(argument: str) -> str:
  return os.path.join(argument, FILE) if os.path.isdir(argument) else argument


def load(arguments: list[str]) -> list[tuple[str, int, dict[str, Any]]]:
  """The records of the files or trial folders, each with its file and its line number."""
  out = []
  for argument in arguments:
    path = path_of(argument)
    with open(path, encoding='utf-8') as f:
      for number, line in enumerate(f, start=1):
        if line.strip():
          out.append((path, number, json.loads(line)))
  return out


def problems_of(record: dict[str, Any]) -> list[str]:
  for field in FIELDS:
    if field not in record:
      return [f'no {field}']
    if field in TEXTS and (not isinstance(record[field], str) or not record[field].strip()):
      return [f'no {field}']
  if record['class'] not in CLASSES:
    return [f'unknown class "{record["class"]}"']
  if not isinstance(record['reviewed'], bool):
    return ['reviewed is not true or false']
  return []


def problems(records: list[tuple[str, int, dict[str, Any]]]) -> list[str]:
  return [f'{path}:{number}: {problem}' for path, number, record in records for problem in problems_of(record)]


def check(arguments: list[str]) -> list[str]:
  return problems(load(arguments))


def count(records: list[tuple[str, int, dict[str, Any]]]) -> dict[str, Any]:
  """The counts by class and by cause, per trial and in total; causes by their total, the largest first."""
  refused = problems(records)
  if refused:
    raise Refused('; '.join(refused))
  trials: list[str] = []
  classes: dict[str, dict[str, int]] = {}
  by_cause: dict[str, dict[str, Any]] = {}
  for _, _, record in records:
    trial = record['trial']
    if trial not in trials:
      trials.append(trial)
    row = classes.setdefault(record['class'], {'total': 0})
    row[trial] = row.get(trial, 0) + 1
    row['total'] += 1
    cause = by_cause.setdefault(record['cause'], {'cause': record['cause'], 'class': record['class'], 'total': 0, 'tasks': []})
    cause[trial] = cause.get(trial, 0) + 1
    cause['total'] += 1
    if record['task'] not in cause['tasks']:
      cause['tasks'].append(record['task'])
  ordered = {name: {**{t: row.get(t, 0) for t in trials}, 'total': row['total']}
             for name, row in sorted(classes.items(), key=lambda item: -item[1]['total'])}
  causes = [{'cause': c['cause'], 'class': c['class'], **{t: c.get(t, 0) for t in trials}, 'total': c['total'], 'tasks': c['tasks']}
            for c in sorted(by_cause.values(), key=lambda c: -c['total'])]
  return {'trials': trials, 'classes': ordered, 'causes': causes}


def table(result: dict[str, Any]) -> list[str]:
  trials = result['trials']
  out = ['| Class | ' + ' | '.join(trials) + ' | Total |', '| --- |' + ' --- |' * (len(trials) + 1)]
  for name, row in result['classes'].items():
    out.append(f'| {name} | ' + ' | '.join(str(row[t]) for t in trials) + f' | {row["total"]} |')
  out += ['', '| Cause | Class | ' + ' | '.join(trials) + ' | Total |', '| --- | --- |' + ' --- |' * (len(trials) + 1)]
  for c in result['causes']:
    out.append(f'| {c["cause"]} | {c["class"]} | ' + ' | '.join(str(c[t]) for t in trials) + f' | {c["total"]} |')
  return out


def main(argv: list[str]) -> int:
  if len(argv) < 2 or argv[0] not in ('check', 'count'):
    print('usage: causes.py check|count <causes.jsonl | trial folder>...')
    return 2
  if argv[0] == 'check':
    found = check(argv[1:])
    for line in found:
      print(line)
    return 1 if found else 0
  try:
    print('\n'.join(table(count(load(argv[1:])))))
  except Refused as e:
    print(f'refused: {e}')
    return 1
  return 0


if __name__ == '__main__':
  sys.exit(main(sys.argv[1:]))
