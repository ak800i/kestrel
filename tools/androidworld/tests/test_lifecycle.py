"""Behaviours 4, 4a, 4b and 4c of plan 9B's Task 5: the attempt's lifecycle through AndroidWorld's real `suite_utils.run`
over a fake environment and fake tasks, with the real bridge client over a fake Kestrel."""

from __future__ import annotations

import json
import os

import pytest
from android_world import checkpointer as checkpointer_lib
from android_world import constants
from android_world import suite_utils

import kestrel_agent
import kestrel_tool
import lifecycle
import run_kestrel
from fakes import FakeBridge, FakeEnv, FakeKestrel, finished, make_task


class Stack:
  def __init__(self, folder, bridge, events):
    self.folder = str(folder)
    self.events = events
    self.ids = iter(f'a{i}' for i in range(100))
    self.bridge = bridge
    self.fresh()

  def fresh(self):
    """A new runner process over the same trial folder: a new context, tool, agent and checkpointer."""
    self.context = lifecycle.AttemptContext(lifecycle.AttemptLedger(self.folder), lambda: next(self.ids))
    self.tool = kestrel_tool.KestrelTool(self.bridge, 'emulator-5570', self.folder, self.context, echo=lambda s: None)
    self.agent = kestrel_agent.KestrelAgent(FakeEnv(self.events), self.tool, self.context)
    self.checkpointer = lifecycle.LifecycleCheckpointer(os.path.join(self.folder, 'checkpoint'), self.context)

  def run(self, tasks, recover=False):
    suite = suite_utils.Suite()
    for task in tasks:
      suite.setdefault(task.name, []).append(task)
    if recover:
      run_kestrel.recover(self.context, self.tool)
    return suite_utils.run(run_kestrel.tracked(suite, self.context), self.agent, checkpointer=self.checkpointer,
                           process_episodes_fn=lambda *a, **k: None)

  def records(self):
    return {f'{e["task_template"]}_{e["instance_id"]}': e for e in checkpointer_lib.IncrementalCheckpointer(os.path.join(self.folder, 'checkpoint')).load()}


def deliveries(kestrel, events):
  return [e for e in events if e.startswith('deliver:')]


@pytest.fixture
def events():
  return []


@pytest.fixture
def kestrel(events):
  return FakeKestrel(events)


def test_a_timeout_and_a_lost_connection_after_the_start_are_counted_failures_that_a_resume_does_not_run_again(tmp_path, events, kestrel):
  outcomes = {'Timeout': lifecycle.TIMEOUT_AFTER_START, 'Lost': lifecycle.CONNECTION_LOST_AFTER_START}

  def task(attempt, goal):
    return 'accepted', {'attempt': attempt, 'phase': 'started', 'claim': 'none', 'done': False, 'fault': outcomes[goal]}, 0

  stack = Stack(tmp_path, FakeBridge(kestrel, task), events)
  tasks = [make_task('Timeout', 'Timeout', events), make_task('Lost', 'Lost', events)]
  stack.run(tasks)
  stack.fresh()
  stack.run(tasks)

  records = stack.records()
  assert records['Timeout_0'][constants.EpisodeConstants.EXCEPTION_INFO] is None
  assert records['Timeout_0'][constants.EpisodeConstants.IS_SUCCESSFUL] == 0.0
  assert records['Lost_0'][constants.EpisodeConstants.EXCEPTION_INFO] is None
  assert len(deliveries(kestrel, events)) == 2


def test_an_evaluators_exception_after_the_run_is_a_counted_failure_and_a_task_setups_exception_stays_retryable(tmp_path, events, kestrel):
  stack = Stack(tmp_path, FakeBridge(kestrel), events)
  setup = make_task('Setup', 'Set up.', events, init_raises=True)
  stack.run([make_task('Check', 'Check.', events, check_raises=True), setup])

  records = stack.records()
  assert records['Check_0'][constants.EpisodeConstants.EXCEPTION_INFO] is None
  assert records['Check_0'][constants.EpisodeConstants.AUX_DATA]['kestrel_failure'] == lifecycle.EVALUATOR_EXCEPTION
  assert records['Setup_0'][constants.EpisodeConstants.EXCEPTION_INFO] is not None

  stack.fresh()
  setup.init_raises = False
  type(setup).initialize_task = lambda self, env: events.append('init:Setup')
  stack.run([make_task('Check', 'Check.', events), setup])
  assert stack.records()['Setup_0'][constants.EpisodeConstants.EXCEPTION_INFO] is None
  assert events.count('init:Check') == 1


def test_a_guard_failure_aborts_through_the_run_saves_no_record_and_a_resume_counts_the_attempt_as_lost(tmp_path, events, kestrel):
  stack = Stack(tmp_path, FakeBridge(kestrel, lambda attempt, goal: ('accepted', None, kestrel_tool.EXIT_ABORT)), events)

  with pytest.raises(lifecycle.RunAbort):
    stack.run([make_task('Guarded', 'Guarded.', events)])
  assert stack.records() == {}

  stack.fresh()
  stack.bridge.task = lambda attempt, goal: ('accepted', finished(attempt), 0)
  stack.run([make_task('Guarded', 'Guarded.', events)], recover=True)
  record = stack.records()['Guarded_0']
  assert record[constants.EpisodeConstants.AUX_DATA]['kestrel_failure'] == lifecycle.LOST_AFTER_START
  assert len(deliveries(kestrel, events)) == 1


def test_a_run_that_aborted_refuses_to_resume_without_a_reviewed_reason(tmp_path, capsys):
  lifecycle.write_abort(str(tmp_path), 'the guard failed', 'a0')

  code = run_kestrel.main(['--console_port', '5570', '--adb_path', 'adb', '--checkpoint_dir', str(tmp_path / 'c'), '--trial', str(tmp_path)])

  assert code == run_kestrel.EXIT_REFUSED
  assert 'resume it only with --after_abort' in capsys.readouterr().out


def test_a_process_that_died_after_kestrel_accepted_the_goal_never_delivers_it_again(tmp_path, events, kestrel):
  stack = Stack(tmp_path, FakeBridge(kestrel), events)
  ledger = stack.context.ledger
  ledger.append('x1', 'Died', 'Died_0', 'prepared')
  ledger.append('x1', 'Died', 'Died_0', 'delivering', goal='Died.')
  kestrel.accepted['x1'] = 1100
  events.append('deliver:x1')

  stack.run([make_task('Died', 'Died.', events)], recover=True)

  assert stack.records()['Died_0'][constants.EpisodeConstants.AUX_DATA]['kestrel_failure'] == lifecycle.LOST_AFTER_START
  assert ('x1', 'started') in [(e.attempt, e.phase) for e in ledger.entries()]
  assert deliveries(kestrel, events) == ['deliver:x1']


def test_a_death_before_the_bridge_call_retries_once_and_an_unreadable_session_counts_the_attempt(tmp_path, events, kestrel):
  stack = Stack(tmp_path, FakeBridge(kestrel), events)
  ledger = stack.context.ledger
  ledger.append('x1', 'Before', 'Before_0', 'prepared')
  ledger.append('x1', 'Before', 'Before_0', 'delivering', goal='Before.')
  stack.run([make_task('Before', 'Before.', events)], recover=True)
  assert stack.records()['Before_0'][constants.EpisodeConstants.IS_SUCCESSFUL] == 1.0
  assert len(deliveries(kestrel, events)) == 1

  other = Stack(tmp_path / 'other', FakeBridge(kestrel), events)
  other.context.ledger.append('y1', 'Unread', 'Unread_0', 'prepared')
  other.context.ledger.append('y1', 'Unread', 'Unread_0', 'delivering', goal='Unread.')
  kestrel.readable = False
  other.run([make_task('Unread', 'Unread.', events)], recover=True)
  assert other.records()['Unread_0'][constants.EpisodeConstants.AUX_DATA]['kestrel_failure'] == lifecycle.LOST_AFTER_START
  assert len(deliveries(kestrel, events)) == 1


def test_a_runner_that_died_while_kestrel_went_on_acting_quiesces_the_attempt_before_anything_else(tmp_path, events, kestrel):
  stack = Stack(tmp_path, FakeBridge(kestrel), events)
  ledger = stack.context.ledger
  for phase in ('prepared', 'delivering', 'started'):
    ledger.append('n1', 'Busy', 'Busy_0', phase)
  kestrel.accepted['n1'] = kestrel.tick()
  kestrel.act('n1')

  stack.run([make_task('Busy', 'Busy.', events), make_task('Next', 'Next.', events)], recover=True)
  kestrel.act('n1')

  assert events.index('quiet:n1') < events.index('init:Next')
  quiet = kestrel.quiet['n1']
  late = [(uptime, outcome) for attempt, uptime, outcome in kestrel.actions if attempt == 'n1' and uptime > quiet]
  assert late and all(outcome == 'dropped' for _, outcome in late)
  assert stack.records()['Busy_0'][constants.EpisodeConstants.AUX_DATA]['kestrel_failure'] == lifecycle.LOST_AFTER_START


def test_a_timeout_is_quiesced_before_its_evaluation_and_a_quiescence_that_fails_aborts_before_the_next_instance(tmp_path, events, kestrel):
  def task(attempt, goal):
    return 'accepted', {'attempt': attempt, 'phase': 'started', 'claim': 'none', 'done': False, 'fault': lifecycle.TIMEOUT_AFTER_START}, 0

  stack = Stack(tmp_path, FakeBridge(kestrel, task), events)
  stack.run([make_task('Slow', 'Slow.', events)])
  attempt = [a for a in kestrel.accepted][0]
  kestrel.act(attempt)
  assert events.index(f'quiet:{attempt}') < events.index('check:Slow')
  assert kestrel.actions[-1][2] == 'dropped'

  late = Stack(tmp_path / 'late', FakeBridge(kestrel, task, quiesce_code=21), events)
  with pytest.raises(lifecycle.RunAbort):
    late.run([make_task('Late', 'Late.', events), make_task('After', 'After.', events)])
  assert 'init:After' not in events
  assert 'check:Late' not in events


def test_the_ledger_records_each_phase_in_its_order(tmp_path, events, kestrel):
  stack = Stack(tmp_path, FakeBridge(kestrel), events)
  stack.run([make_task('Plain', 'Plain.', events)])

  with open(os.path.join(stack.folder, lifecycle.LEDGER), encoding='utf-8') as f:
    phases = [json.loads(line)['phase'] for line in f]
  assert phases == ['prepared', 'delivering', 'started', 'ended', 'evaluated']
