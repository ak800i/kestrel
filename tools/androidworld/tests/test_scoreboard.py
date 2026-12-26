"""The per-task scoreboard of plan 9B (the owner's rule of 23 December 2026): staleness, configurations, rates, the
projection, the gate of a full run and the order of the tasks to measure again."""

from __future__ import annotations

import json
import subprocess

import pytest

import scoreboard


def trial(folder, commit, scores, configuration='b', model=None, start=1000.0, seconds=60.0, causes=None):
  """A trial folder with its manifest, its tasks' outcomes, its ledger (each task `seconds` long, one after the other from
  `start`) and the causes of its failures."""
  folder.mkdir(parents=True)
  manifest = {'kind': 'part', 'kestrel': {'commit': commit, 'apkSha256': f'apk-{commit}', 'configuration': configuration, 'model': model}}
  (folder / 'manifest.json').write_text(json.dumps(manifest), encoding='utf-8')
  tasks, ledger = [], []
  time = start
  for number, (task, score) in enumerate(scores.items()):
    attempt = f'{folder.name}-{number}'
    ledger.append({'attempt': attempt, 'task': task, 'instance': f'{task}_0', 'phase': 'prepared', 'time': time + 5})
    time += seconds
    ledger.append({'attempt': attempt, 'task': task, 'instance': f'{task}_0', 'phase': 'evaluated', 'time': time, 'score': score})
    tasks.append({'attempt': attempt, 'task': task, 'instance': f'{task}_0', 'phase': 'evaluated', 'retryable': False, 'score': score})
  (folder / 'tasks.jsonl').write_text(''.join(json.dumps(t) + '\n' for t in tasks), encoding='utf-8')
  (folder / 'attempts.jsonl').write_text(''.join(json.dumps(e) + '\n' for e in ledger), encoding='utf-8')
  if causes:
    (folder / 'causes.jsonl').write_text(''.join(json.dumps({'task': t, 'id': c}) + '\n' for t, c in causes.items()), encoding='utf-8')
  return folder


def same_when(equal):
  """A rule of equivalence of commits from the pairs that change nothing between them."""
  return lambda a, b: a == b or {a, b} in [set(p) for p in equal]


class Repository:
  """A git repository with the .gitattributes of Kestrel's neutral paths, in which each commit changes one file."""

  def __init__(self, path):
    self.path = path
    path.mkdir()
    self.git('init', '-q')
    self.commit('.gitattributes', 'tools/eval/** kestrel-neutral\ntools/androidworld/** kestrel-neutral\ndocs/** kestrel-neutral\n*.md kestrel-neutral\n')

  def git(self, *arguments):
    return subprocess.run(['git', '-C', str(self.path), '-c', 'user.email=t@t', '-c', 'user.name=t', *arguments],
                          check=True, capture_output=True, text=True).stdout.strip()

  def commit(self, path, text='changed\n'):
    file = self.path / path
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(text, encoding='utf-8')
    self.git('add', path)
    self.git('commit', '-q', '-m', path)
    return self.git('rev-parse', 'HEAD')


def test_evidence_stays_fresh_across_a_commit_of_documents_and_unrelated_scripts_and_goes_stale_across_one_that_changes_kestrel(tmp_path):
  repository = Repository(tmp_path / 'repo')
  measured = repository.commit('core/agent/Agent.kt')
  history = scoreboard.History(str(repository.path))

  for path in ('docs/superpowers/plans/plan.md', 'README.md', 'scripts/a71.ps1', 'scripts/tests/AndroidWorld.Tests.ps1',
               'tools/androidworld/tests/test_runner.py', 'tools/androidworld/summary.py', 'tools/androidworld/scoreboard.py'):
    head = repository.commit(path)
    assert history.same(measured, head), path

  for path in ('core/agent/src/main/kotlin/dev/kestrel/agent/prompt/SystemPrompt.kt', 'app/src/main/Main.kt', 'tools/androidworld/kestrel_agent.py',
               'tools/eval/src/main/kotlin/Benchmark.kt', 'scripts/androidworld.ps1', 'scripts/lib/Kestrel.ps1'):
    before = repository.git('rev-parse', 'HEAD')
    head = repository.commit(path)
    assert not history.same(before, head), path
    assert not history.same(measured, head), path
  assert not history.same(measured, 'f' * 40)


def test_the_board_reads_only_the_trials_of_its_configuration_and_model(tmp_path):
  trial(tmp_path / 'androidworld-r4-b1-1', 'c1', {'A': 1.0, 'B': 0.0})
  trial(tmp_path / 'androidworld-r4-a-1', 'c1', {'A': 0.0, 'B': 1.0}, configuration='a')
  trial(tmp_path / 'androidworld-strongest-1', 'c1', {'A': 0.0, 'B': 1.0}, model='other-model')
  trial(tmp_path / 'androidworld-run-1' / 'trial-1', 'c1', {'B': 0.0})

  read = scoreboard.load(str(tmp_path), configuration='b', model=None)
  board = scoreboard.board(['A', 'B'], read, head='c1', same=same_when([]))

  assert sorted((o.trial, o.task, o.score) for o in read.outcomes) == [
      ('androidworld-r4-b1-1', 'A', 1.0), ('androidworld-r4-b1-1', 'B', 0.0), ('androidworld-run-1/trial-1', 'B', 0.0)]
  assert [(t['task'], t['rate'], t['trials']) for t in board['tasks']] == [('A', 1.0, 1), ('B', 0.0, 2)]
  other = scoreboard.board(['A', 'B'], scoreboard.load(str(tmp_path), configuration='a', model=None), head='c1', same=same_when([]))
  assert [(t['task'], t['rate']) for t in other['tasks']] == [('A', 0.0), ('B', 1.0)]


def test_a_task_s_rate_pools_its_trials_at_commits_that_change_nothing_and_leaves_out_older_behaviour(tmp_path):
  trial(tmp_path / 'androidworld-r4-b1-1', 'old', {'A': 0.0}, start=100)
  trial(tmp_path / 'androidworld-r4-b2-1', 'old', {'A': 0.0}, start=200)
  trial(tmp_path / 'androidworld-run-1' / 'trial-1', 'c1', {'A': 1.0}, start=300)
  trial(tmp_path / 'androidworld-run-1' / 'trial-2', 'c1', {'A': 0.0}, start=400)
  trial(tmp_path / 'androidworld-run-2' / 'trial-1', 'c2', {'A': 1.0}, start=500)

  board = scoreboard.board(['A'], scoreboard.load(str(tmp_path), 'b', None), head='c2', same=same_when([('c1', 'c2')]))

  task = board['tasks'][0]
  assert (task['state'], task['trials'], task['passes'], task['commit']) == ('fresh', 3, 2, 'c2')
  assert task['rate'] == pytest.approx(2 / 3)


def test_the_projection_counts_fresh_tasks_at_their_rate_and_names_stale_and_unmeasured_ones_apart(tmp_path):
  trial(tmp_path / 'androidworld-r4-b1-1', 'old', {'C': 1.0, 'D': 0.0}, start=100)
  trial(tmp_path / 'androidworld-run-1' / 'trial-1', 'head', {'A': 1.0, 'B': 0.0}, start=300)
  trial(tmp_path / 'androidworld-run-1' / 'trial-2', 'head', {'A': 1.0, 'B': 1.0}, start=400)

  board = scoreboard.board(['A', 'B', 'C', 'D', 'E'], scoreboard.load(str(tmp_path), 'b', None), head='head', same=same_when([]))

  assert board['counts'] == {'tasks': 5, 'fresh': 2, 'stale': 2, 'unmeasured': 1, 'unknown': 3}
  assert board['projection']['freshOnly'] == pytest.approx(100 * 1.5 / 5)
  assert board['projection']['withStale'] == pytest.approx(100 * 2.5 / 5)
  assert [(t['task'], t['rate'], t['commit']) for t in board['stale']] == [('C', 1.0, 'old'), ('D', 0.0, 'old')]
  assert board['unmeasured'] == ['E']


@pytest.mark.parametrize('passes, stale, allowed', [
    (22, False, True),   # 22 of 25, 88.0 %, every task measured at HEAD
    (21, False, False),  # 84.0 %
    (25, True, False),   # 100 % at their rates, but one task measured before HEAD only
])
def test_a_full_run_is_allowed_only_at_88_percent_or_more_with_no_unknown_task(tmp_path, passes, stale, allowed):
  scores = {f'T{i:02}': 1.0 if i < passes else 0.0 for i in range(25)}
  if stale:
    trial(tmp_path / 'androidworld-run-0' / 'trial-1', 'old', {'T00': scores.pop('T00')})
  trial(tmp_path / 'androidworld-run-1' / 'trial-1', 'head', scores)

  board = scoreboard.board([f'T{i:02}' for i in range(25)], scoreboard.load(str(tmp_path), 'b', None), head='head', same=same_when([]))

  assert board['gate']['fullRun'] is allowed
  assert board['gate']['threshold'] == 88.0


def test_the_tasks_to_measure_again_are_the_stale_and_unmeasured_ones_quickest_first(tmp_path):
  trial(tmp_path / 'androidworld-r4-b1-1', 'old', {'Slow': 0.0}, seconds=600, start=0)
  trial(tmp_path / 'androidworld-r4-b2-1', 'old', {'Quick': 1.0, 'Middle': 0.0}, seconds=120, start=0)
  trial(tmp_path / 'androidworld-r4-b3-1', 'old', {'Middle': 0.0}, seconds=300, start=10000)
  trial(tmp_path / 'androidworld-run-1' / 'trial-1', 'head', {'Fresh': 1.0}, seconds=30, start=20000)

  board = scoreboard.board(['Fresh', 'Middle', 'New', 'Quick', 'Slow'], scoreboard.load(str(tmp_path), 'b', None), head='head', same=same_when([]))

  # Each task's time is its own (from its start, 5 s after the previous score, to its score) and the median reset of 5 s:
  # Quick 120 s; Middle 120 s and 300 s, a median of 210 s; Slow 600 s; Fresh 30 s; New, never measured, their median.
  assert [(t['task'], t['seconds']) for t in board['remeasure']] == [('Quick', 120), ('New', 165), ('Middle', 210), ('Slow', 600)]
  assert board['remeasure'][0]['tasksPerMinute'] == pytest.approx(60 / 120)
  assert board['remeasureMinutes'] == pytest.approx(sum(t['seconds'] for t in board['remeasure']) / 60)


def test_the_failing_tasks_are_listed_by_the_cause_of_their_newest_record(tmp_path):
  trial(tmp_path / 'androidworld-r3-b1-1', 'old', {'A': 0.0, 'B': 0.0}, start=0, causes={'A': 'Unavailable check', 'B': 'Consent'})
  trial(tmp_path / 'androidworld-r4-b1-1', 'old', {'A': 0.0, 'B': 0.0, 'C': 1.0}, start=5000, causes={'A': 'Incorrect completion'})
  trial(tmp_path / 'androidworld-run-1' / 'trial-1', 'head', {'D': 0.0}, start=9000)

  board = scoreboard.board(['A', 'B', 'C', 'D'], scoreboard.load(str(tmp_path), 'b', None), head='head', same=same_when([]))

  assert board['failingByCause'] == {'Consent': ['B'], 'Incorrect completion': ['A'], 'no cause recorded': ['D']}
