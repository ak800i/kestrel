"""Decision 22's platform gate (plan 9B, Task 6): its reference read never disturbs the tree that it checks."""

from __future__ import annotations

import types

import platform_gate

DUMP = '<hierarchy><node text="Chrome" content-desc="" /><node text="" content-desc="Phone" /></hierarchy>'


class Env:
  def __init__(self, events):
    self.events = events

  def reset(self, go_home=False):
    self.events.append('reset')

  def get_state(self, wait_to_stabilize=False):
    self.events.append('forest')
    elements = [types.SimpleNamespace(text='Chrome', content_description=None),
                types.SimpleNamespace(text=None, content_description='Phone')]
    return types.SimpleNamespace(ui_elements=elements)


class Adb:
  def __init__(self, events):
    self.events = events

  def run(self, *args, timeout=120):
    self.events.append(' '.join(args))
    return DUMP if 'uiautomator' in args else ''


def test_the_dump_comes_after_every_forest_read(monkeypatch):
  # `uiautomator dump` connects a UiAutomation without FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, so Android unbinds
  # every accessibility service, the forwarder too, while it runs.
  monkeypatch.setattr(platform_gate.time, 'sleep', lambda seconds: None)
  events = []

  trips = platform_gate.round_trips(Env(events), Adb(events))

  assert events == ['reset', 'forest', 'shell input keyevent KEYCODE_HOME', 'forest', 'exec-out uiautomator dump /dev/tty']
  assert [t['found'] for t in trips] == [2, 2]
  assert [t['labels'] for t in trips] == [2, 2]
