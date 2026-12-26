"""Behaviour 9 of plan 9B's Task 5: aggregation and comparison of trials."""

from __future__ import annotations

import json

import pytest
from android_world import checkpointer as checkpointer_lib

import compare
import summary


def trial(folder, scores, claims, fingerprint='f1'):
  folder.mkdir()
  tasks = [{'task': name, 'instance': 0, 'digest': name} for name in scores]
  (folder / 'manifest.json').write_text(json.dumps({'fingerprint': {'sha256': fingerprint}, 'androidWorld': {'tasks': tasks}, 'kestrel': {'configuration': 'b'}}))
  checkpoint = checkpointer_lib.IncrementalCheckpointer(str(folder / 'checkpoint'))
  lines = []
  for name, score in scores.items():
    checkpoint.save_episodes([{'goal': name, 'task_template': name, 'instance_id': 0, 'is_successful': score, 'exception_info': None,
                               'episode_length': 1, 'run_time': 1.0, 'aux_data': None}], f'{name}_0')
    lines.append({'task': name, 'instance': f'{name}_0', 'line': {'claim': claims[name], 'termination': 'FINISHED', 'credits': 1.0, 'steps': 2}})
  (folder / 'tasks.jsonl').write_text(''.join(json.dumps(l) + '\n' for l in lines))
  return str(folder)


def test_the_rate_is_the_mean_of_official_scores_and_false_completions_count_only_claims_of_completion(tmp_path):
  folder = trial(tmp_path / 't1', {'A': 1.0, 'B': 0.0, 'C': 0.5, 'D': 0.0}, {'A': 'complete', 'B': 'complete', 'C': 'impossible', 'D': 'none'})

  result = summary.aggregate([folder])['trials'][0]

  assert result['successRate'] == pytest.approx(37.5)
  assert result['falseCompletionRate'] == pytest.approx(50.0)
  assert result['claims'] == {'complete': 2, 'impossible': 1, 'none': 1}


def test_three_trials_give_their_mean_range_deviation_and_pass3_and_different_fingerprints_are_refused(tmp_path):
  claims = {'A': 'complete', 'B': 'complete'}
  folders = [trial(tmp_path / f't{i}', {'A': 1.0, 'B': b}, claims) for i, b in enumerate([1.0, 0.0, 1.0])]

  result = summary.aggregate(folders)

  assert result['mean'] == pytest.approx(250 / 3)
  assert result['range'] == [50.0, 100.0]
  assert result['standardDeviation'] == pytest.approx(28.8675, abs=1e-3)
  assert result['passAll'] == 50.0
  assert summary.final_set(result, [f't{i}' for i in range(3)]) == {'criterion': False, 'allAbove': False}
  with pytest.raises(summary.Refused):
    summary.final_set(result, ['t0', 't1', 'other'])
  other = trial(tmp_path / 'x', {'A': 1.0, 'B': 1.0}, claims, fingerprint='f2')
  with pytest.raises(summary.Refused):
    summary.aggregate(folders[:2] + [other])


def test_into_replaces_only_the_marked_block_and_refuses_a_doubled_marker(tmp_path):
  result = summary.aggregate([trial(tmp_path / 't1', {'A': 1.0}, {'A': 'complete'})])
  doc = tmp_path / 'doc.md'
  doc.write_text('before\n<!-- androidworld-results spec -->\nold\n<!-- /androidworld-results -->\nafter\n', encoding='utf-8')

  summary.write_into(str(doc), result)

  text = doc.read_text(encoding='utf-8')
  assert text.startswith('before\n<!-- androidworld-results spec -->\n| Trial |') and text.endswith('<!-- /androidworld-results -->\nafter\n')
  doc.write_text(text + text, encoding='utf-8')
  with pytest.raises(summary.Refused):
    summary.write_into(str(doc), result)


def test_compare_sets_aggregates_side_by_side_without_joining_them(tmp_path):
  a = summary.aggregate([trial(tmp_path / 'a', {'A': 1.0}, {'A': 'complete'})])
  b = summary.aggregate([trial(tmp_path / 'b', {'A': 0.0}, {'A': 'none'})])

  rows = compare.rows([('(a)', a), ('(b)', b)])

  assert '| (a) | 100.0% | 100.0 |' in rows and '| (b) | 0.0% | 0.0 |' in rows
  assert '| A_0 | 1 | 0 |' in rows


def test_an_action_performed_after_its_attempts_quiet_time_is_named(tmp_path):
  import lifecycle
  ledger = lifecycle.AttemptLedger(str(tmp_path))
  ledger.append('a1', 'T', 'T_0', 'ended', quietUptimeMs=500)
  ledger.append('a2', 'U', 'U_0', 'ended', quietUptimeMs=900)
  (tmp_path / 'actions.txt').write_text('actions=4 a1:tap:400:performed,a1:tap:600:dropped,a1:swipe:700:performed,a2:tap:800:performed\n')

  assert summary.quiet_violations(str(tmp_path)) == ['a1:swipe:700 after its quiet time 500']
