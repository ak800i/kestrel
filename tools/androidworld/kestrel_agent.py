"""Kestrel as AndroidWorld's agent (plan 9B, decision 3): one step, the whole goal.

At the first `step` of an episode, `KestrelAgent` hands the goal to Kestrel once through `:tools:eval`'s `androidworld
task` with the task's AndroidWorld budget as its step limit, passes the run's answer to AndroidWorld as an `answer`
action, quiesces the attempt (R3-2), and returns `done` exactly when the run made a final claim (decision 25). The later
steps of the episode return `done=False` at once and touch nothing. `reset` resets the environment, hides the pointer
location that android_env shows, as AndroidWorld's own agents do, and forgets the episode, so that nothing of one episode
reaches the next (I5).
"""

from __future__ import annotations

from typing import Any, Protocol

from android_world.agents import base_agent
from android_world.env import interface
from android_world.env import json_action

import lifecycle

# The task line's fields that the step's data keeps: kinds and counts only, never the answer or a text (behaviour 5).
DATA_FIELDS = ('attempt', 'phase', 'termination', 'claim', 'audit', 'done', 'steps', 'workMs', 'credits', 'models', 'switches', 'mode',
               'context', 'answerFrom', 'asked', 'blocked', 'servicesRestored', 'forwarderSha256', 'limits', 'error', 'failure', 'fault')


class Tool(Protocol):
  def run_task(self, goal: str, budget: int, attempt: str) -> dict[str, Any]: ...

  def quiesce(self, attempt: str) -> int: ...


class KestrelAgent(base_agent.EnvironmentInteractingAgent):
  """Kestrel on AndroidWorld; [lines] keeps each episode's task line for the runner's `tasks.jsonl`."""

  def __init__(self, env: interface.AsyncEnv, tool: Tool, context: lifecycle.AttemptContext, name: str = 'kestrel'):
    super().__init__(env, name, transition_pause=None)
    self._tool = tool
    self._context = context
    self.lines: dict[str, dict[str, Any]] = {}
    self._forget()

  def _forget(self) -> None:
    self._line: dict[str, Any] | None = None
    self._ended = False
    self._answer: str | None = None
    self._attempt: str | None = None

  def reset(self, go_home: bool = False) -> None:
    super().reset(go_home)
    # android_env turns on Android's pointer location, which draws each gesture's trail and the coordinates over every app,
    # so they would be in Kestrel's screenshots; AndroidWorld's own agents hide it at each reset (plan 9B, A71).
    self.env.hide_automation_ui()
    self._forget()
    self._attempt = self._context.prepared()

  def step(self, goal: str) -> base_agent.AgentInteractionResult:
    if self._ended:
      return base_agent.AgentInteractionResult(False, {'kestrel': 'ended'})
    self._ended = True
    attempt = self._attempt
    if attempt is None:
      raise RuntimeError('step before reset')
    try:
      line = self._tool.run_task(goal, self._max_steps, attempt)
    except lifecycle.KestrelMachineryError:
      self._tool.quiesce(attempt)
      raise
    try:
      answer = line.get('answer') or ''
      if line.get('answerFrom') not in (None, 'none') and answer:
        self.env.execute_action(json_action.JSONAction(action_type=json_action.ANSWER, text=answer))
        self._answer = answer
    except Exception as e:  # pylint: disable=broad-exception-caught
      # After `started` a fault of the machinery is a counted failure, not an exception (decision 24).
      line = line | {'fault': line.get('fault') or lifecycle.ADAPTER_FAULT_AFTER_START, 'answerError': type(e).__name__}
    quiet = self._tool.quiesce(attempt)
    self._context.phase('ended', quietUptimeMs=quiet, done=bool(line.get('done')), claim=line.get('claim'), fault=line.get('fault'))
    self._line = line
    self.lines[attempt] = line
    data = {k: line.get(k) for k in DATA_FIELDS if k in line}
    return base_agent.AgentInteractionResult(bool(line.get('done')), {'kestrel': data})
