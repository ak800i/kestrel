"""Aggregation of AndroidWorld trials (plan 9B, decision 21): `summary.py <trial folder>... [--final-set <file>]
[--into <file>...]`.

It reads each folder's manifest, AndroidWorld's checkpoint, `tasks.jsonl` and `attempts.jsonl`, refuses folders whose
harness fingerprints differ, and writes `summary.json` into the first folder: per trial the success rate (the mean of the
official scores over its instances), the false-completion rate over claims of completion only (decision 25), the
counts of terminations, claims and audit outcomes, the exclusions, the failures after `started` by kind, the blocks by
rule, the credits, steps and time; with three trials their mean, range, sample standard deviation and pass3.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import statistics
import sys
from collections import Counter
from typing import Any

from android_world import checkpointer as checkpointer_lib
from android_world import constants

import lifecycle

COATI = 86.5
CHECKPOINT = 'checkpoint'
MARKER = re.compile(r'<!-- androidworld-results (\w+) -->\n.*?<!-- /androidworld-results -->', re.DOTALL)


class Refused(Exception):
  pass


def _lines(path: str) -> list[dict[str, Any]]:
  if not os.path.exists(path):
    return []
  with open(path, encoding='utf-8') as f:
    return [json.loads(line) for line in f if line.strip()]


def quiet_violations(folder: str) -> list[str]:
  """The actions that Kestrel performed for an attempt after the attempt was verified quiet (R3-2): its action records
  (`actions.txt`, one line for each boot) against the quiet times of the ledger, which are of the same boot."""
  path = os.path.join(folder, 'actions.txt')
  if not os.path.exists(path):
    return []
  quiet = {}
  for entry in lifecycle.AttemptLedger(folder).entries():
    if entry.phase == 'ended' and entry.extra.get('quietUptimeMs') is not None:
      quiet[entry.attempt] = entry.extra['quietUptimeMs']
  found = []
  with open(path, encoding='utf-8') as f:
    for line in f:
      for item in line.split(' ', 1)[-1].strip().split(','):
        parts = item.split(':')
        if len(parts) != 4:
          continue
        attempt, kind, uptime, outcome = parts[0], parts[1], int(parts[2]), parts[3]
        if outcome == 'performed' and attempt in quiet and uptime > quiet[attempt]:
          found.append(f'{attempt}:{kind}:{uptime} after its quiet time {quiet[attempt]}')
  return found


def trial(folder: str) -> dict[str, Any]:
  with open(os.path.join(folder, 'manifest.json'), encoding='utf-8') as f:
    manifest = json.load(f)
  episodes = checkpointer_lib.IncrementalCheckpointer(os.path.join(folder, CHECKPOINT)).load()
  by_instance = {}
  for e in episodes:
    by_instance[f'{e[constants.EpisodeConstants.TASK_TEMPLATE]}_{e[constants.EpisodeConstants.INSTANCE_ID]}'] = e
  planned = [f'{t["task"]}_{t["instance"]}' for t in manifest['androidWorld']['tasks']]
  lines = {line['instance']: line for line in _lines(os.path.join(folder, 'tasks.jsonl'))}
  scores: dict[str, float] = {}
  excluded = []
  for instance in planned:
    episode = by_instance.get(instance)
    if episode is None or episode.get(constants.EpisodeConstants.EXCEPTION_INFO) is not None:
      excluded.append(instance)
      continue
    scores[instance] = lifecycle.score(episode) or 0.0
  claims = Counter()
  terminations = Counter()
  audits = Counter()
  blocks = Counter()
  failures = Counter()
  false_completions = 0
  credits = 0.0
  steps = 0
  for instance, line in lines.items():
    kestrel = line.get('line') or {}
    claims[kestrel.get('claim', 'none')] += 1
    terminations[kestrel.get('termination') or 'none'] += 1
    audits[kestrel.get('audit', 'not-run')] += 1
    blocks.update(kestrel.get('blocked') or [])
    if line.get('failure'):
      failures[line['failure']] += 1
    if kestrel.get('claim') == 'complete' and scores.get(instance, 0.0) < 1.0:
      false_completions += 1
    credits += kestrel.get('credits') or 0.0
    steps += kestrel.get('steps') or 0
  complete_claims = claims.get('complete', 0)
  return {
      'folder': os.path.basename(os.path.normpath(folder)),
      'fingerprint': manifest.get('fingerprint', {}).get('sha256'),
      'instances': len(planned),
      'scored': len(scores),
      'excluded': excluded,
      'successRate': 100.0 * sum(scores.values()) / len(planned) if planned else 0.0,
      'scores': scores,
      'falseCompletionRate': 100.0 * false_completions / complete_claims if complete_claims else None,
      'claims': dict(claims),
      'terminations': dict(terminations),
      'audits': dict(audits),
      'blocks': dict(blocks),
      'failuresAfterStart': dict(failures),
      'credits': round(credits, 2),
      'steps': steps,
      'kestrel': manifest.get('kestrel'),
      'actionsAfterQuiet': quiet_violations(folder),
  }


def aggregate(folders: list[str]) -> dict[str, Any]:
  trials = [trial(f) for f in folders]
  prints = {t['fingerprint'] for t in trials}
  if len(prints) != 1 or None in prints:
    raise Refused('the trials do not share one harness fingerprint: ' + ', '.join(f'{t["folder"]}={t["fingerprint"]}' for t in trials))
  rates = [t['successRate'] for t in trials]
  out: dict[str, Any] = {'trials': trials, 'coati': COATI}
  if len(trials) >= 2:
    tasks = sorted(set().union(*(t['scores'].keys() for t in trials)))
    passes = {task: sum(1 for t in trials if t['scores'].get(task, 0.0) >= 1.0) for task in tasks}
    out |= {
        'mean': statistics.mean(rates),
        'range': [min(rates), max(rates)],
        'standardDeviation': statistics.stdev(rates),
        'passAll': 100.0 * sum(1 for n in passes.values() if n == len(trials)) / len(tasks) if tasks else 0.0,
        'passes': passes,
    }
  return out


def final_set(summary: dict[str, Any], declared: list[str]) -> dict[str, Any]:
  names = [t['folder'] for t in summary['trials']]
  if sorted(names) != sorted(declared) or len(declared) != 3:
    raise Refused(f'the folders {names} are not the predeclared final set {declared}')
  return {'criterion': summary['mean'] > COATI, 'allAbove': all(t['successRate'] > COATI for t in summary['trials'])}


def block(summary: dict[str, Any], form: str) -> str:
  rows = [f'| {t["folder"]} | {t["successRate"]:.1f}% | {t["scored"]}/{t["instances"]} | {t["credits"]} |' for t in summary['trials']]
  text = '| Trial | Success | Scored | AI Credits |\n| --- | --- | --- | --- |\n' + '\n'.join(rows)
  if 'mean' in summary:
    text += f'\n\nMean {summary["mean"]:.1f}% (range {summary["range"][0]:.1f} to {summary["range"][1]:.1f}, sample SD {summary["standardDeviation"]:.1f}); Coati {COATI}%.'
  return f'<!-- androidworld-results {form} -->\n{text}\n<!-- /androidworld-results -->'


def write_into(path: str, summary: dict[str, Any]) -> None:
  with open(path, encoding='utf-8') as f:
    text = f.read()
  found = MARKER.findall(text)
  if len(found) != 1:
    raise Refused(f'{path} holds {len(found)} androidworld-results blocks, not one')
  replaced = MARKER.sub(lambda m: block(summary, m.group(1)), text)
  with open(path, 'w', encoding='utf-8', newline='\n') as f:
    f.write(replaced)


def main(argv: list[str]) -> int:
  parser = argparse.ArgumentParser(description='Aggregates AndroidWorld trials of one harness (plan 9B).')
  parser.add_argument('folders', nargs='+')
  parser.add_argument('--final-set')
  parser.add_argument('--into', action='append', default=[])
  args = parser.parse_args(argv)
  try:
    summary = aggregate(args.folders)
    if args.final_set:
      with open(args.final_set, encoding='utf-8') as f:
        summary['finalSet'] = final_set(summary, json.load(f)['folders'])
    for path in args.into:
      write_into(path, summary)
  except Refused as e:
    print(f'REFUSED: {e}')
    return 2
  with open(os.path.join(args.folders[0], 'summary.json'), 'w', encoding='utf-8', newline='\n') as f:
    json.dump(summary, f, indent=1, sort_keys=True, default=lambda v: None if isinstance(v, float) and math.isnan(v) else str(v))
    f.write('\n')
  for t in summary['trials']:
    print(f'{t["folder"]}: {t["successRate"]:.1f}% over {t["instances"]} instances, {t["scored"]} scored, credits {t["credits"]}')
  return 0


if __name__ == '__main__':
  sys.exit(main(sys.argv[1:]))
