"""Behaviours 1, 2, 3 and 5 of plan 9B's Task 5: the agent's one step, its reset, its answer and its step data."""

from __future__ import annotations

import pytest

import kestrel_agent
import lifecycle
from fakes import FakeEnv


class Tool:
  def __init__(self, lines):
    self.lines = list(lines)
    self.calls = []
    self.quiesced = []

  def run_task(self, goal, budget, attempt):
    self.calls.append((goal, budget, attempt))
    line = self.lines.pop(0)
    if isinstance(line, BaseException):
      raise line
    return line | {'attempt': attempt}

  def quiesce(self, attempt):
    self.quiesced.append(attempt)
    return 5000


def agent_of(tmp_path, tool):
  ids = iter(f'a{i}' for i in range(10))
  context = lifecycle.AttemptContext(lifecycle.AttemptLedger(str(tmp_path)), lambda: next(ids))
  env = FakeEnv()
  return kestrel_agent.KestrelAgent(env, tool, context), context, env


def episode(agent, context, goal, budget, instance):
  context.begin(instance.rsplit('_', 1)[0], instance)
  agent.reset(True)
  agent.set_max_steps(budget)
  return [agent.step(goal) for _ in range(3)]


DONE = {'phase': 'ended', 'termination': 'FINISHED', 'claim': 'complete', 'done': True, 'answerFrom': 'say', 'answer': 'Ana, Ben',
        'steps': 4, 'credits': 1.5, 'asked': ['confirm'], 'fault': None}


def test_the_first_step_runs_the_tool_once_with_the_goal_and_the_budget_and_later_steps_run_nothing(tmp_path):
  tool = Tool([DONE])
  agent, context, _ = agent_of(tmp_path, tool)

  results = episode(agent, context, 'List the contacts.', 30, 'ContactsList_0')

  assert tool.calls == [('List the contacts.', 30, 'a0')]
  assert results[0].done is True
  assert [r.done for r in results[1:]] == [False, False]
  assert [r.data for r in results[1:]] == [{'kestrel': 'ended'}] * 2
  assert tool.quiesced == ['a0']


def test_each_reset_hides_the_pointer_location_that_android_env_shows_as_androidworlds_own_agents_do(tmp_path):
  # android_env turns on Android's pointer location, whose trails and coordinates are drawn over every app; AndroidWorld's
  # agents hide it at each reset (plan 9B, A71), and Kestrel's screenshots must not hold it either.
  tool = Tool([DONE, DONE])
  agent, context, env = agent_of(tmp_path, tool)

  episode(agent, context, 'First goal.', 10, 'First_0')
  episode(agent, context, 'Second goal.', 10, 'Second_0')

  assert env.events == ['reset', 'hide-automation-ui'] * 2


def test_a_second_episode_on_the_same_agent_gets_nothing_of_a_first_one_that_failed(tmp_path):
  failed = {'phase': 'started', 'claim': 'none', 'done': False, 'answerFrom': 'say', 'answer': 'stale', 'fault': lifecycle.TIMEOUT_AFTER_START}
  quiet = {'phase': 'ended', 'claim': 'complete', 'done': True, 'answerFrom': 'none', 'answer': '', 'fault': None}
  tool = Tool([failed, quiet])
  agent, context, env = agent_of(tmp_path, tool)

  first = episode(agent, context, 'First goal.', 10, 'First_0')
  second = episode(agent, context, 'Second goal.', 20, 'Second_0')

  assert tool.calls == [('First goal.', 10, 'a0'), ('Second goal.', 20, 'a1')]
  assert first[0].done is False and second[0].done is True
  assert env.interaction_cache == ''
  assert agent.lines['a1']['fault'] is None
  assert second[0].data['kestrel']['attempt'] == 'a1'


def test_done_follows_the_line_and_an_answer_is_given_once_after_the_run_and_none_for_answer_from_none(tmp_path):
  none = {'phase': 'ended', 'claim': 'impossible', 'done': True, 'answerFrom': 'none', 'answer': '', 'fault': None}
  tool = Tool([DONE, none])
  agent, context, env = agent_of(tmp_path, tool)

  episode(agent, context, 'Which contacts?', 10, 'A_0')
  assert env.answers == ['Ana, Ben']
  episode(agent, context, 'Impossible goal.', 10, 'B_0')
  assert env.answers == ['Ana, Ben']


def test_the_step_data_holds_kinds_and_counts_but_no_answer_or_text(tmp_path):
  tool = Tool([DONE | {'path': '1:open_app', 'fronts': 'com.x@1', 'usage': '1.5/1/2/0/0'}])
  agent, context, _ = agent_of(tmp_path, tool)

  data = episode(agent, context, 'List the contacts.', 10, 'A_0')[0].data['kestrel']

  assert 'answer' not in data and 'path' not in data and 'fronts' not in data and 'usage' not in data
  assert data['claim'] == 'complete' and data['steps'] == 4 and data['asked'] == ['confirm']


def test_a_goal_that_was_not_delivered_raises_after_its_attempt_was_quiesced(tmp_path):
  tool = Tool([lifecycle.KestrelMachineryError('not delivered')])
  agent, context, _ = agent_of(tmp_path, tool)

  with pytest.raises(lifecycle.KestrelMachineryError):
    episode(agent, context, 'Goal.', 10, 'A_0')
  assert tool.quiesced == ['a0']
