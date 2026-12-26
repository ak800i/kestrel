"""Comparison of aggregated AndroidWorld results (plan 9B, decision 21): `compare.py <summary.json>...` sets
configurations, models or builds side by side, by task and in total, with Coati's published row, and never joins their
trials.
"""

from __future__ import annotations

import json
import sys
from typing import Any

import summary as summary_lib


def rows(summaries: list[tuple[str, dict[str, Any]]]) -> list[str]:
  out = ['| Results | Mean success | Trials |', '| --- | --- | --- |']
  for name, s in summaries:
    rates = [t['successRate'] for t in s['trials']]
    mean = s.get('mean', rates[0] if rates else 0.0)
    out.append(f'| {name} | {mean:.1f}% | {", ".join(f"{r:.1f}" for r in rates)} |')
  out.append(f'| Coati (paper) | {summary_lib.COATI}% | 89.7, 87.1, 82.8 |')
  tasks = sorted(set().union(*(set(t['scores']) for _, s in summaries for t in s['trials'])))
  out += ['', '| Task | ' + ' | '.join(name for name, _ in summaries) + ' |', '| --- |' + ' --- |' * len(summaries)]
  for task in tasks:
    cells = []
    for _, s in summaries:
      values = [t['scores'].get(task) for t in s['trials']]
      cells.append('/'.join('-' if v is None else f'{v:g}' for v in values))
    out.append(f'| {task} | ' + ' | '.join(cells) + ' |')
  return out


def main(argv: list[str]) -> int:
  summaries = []
  for path in argv:
    with open(path, encoding='utf-8') as f:
      summaries.append((path, json.load(f)))
  print('\n'.join(rows(summaries)))
  return 0


if __name__ == '__main__':
  sys.exit(main(sys.argv[1:]))
