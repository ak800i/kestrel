"""Decision 22's platform gate (plan 9B, Task 6): its reference read never disturbs the tree that it checks."""

from __future__ import annotations

import types

import platform_gate

DUMP = '<hierarchy><node text="Chrome" content-desc="" /><node text="" content-desc="Phone" /></hierarchy>'


ACCESSIBILITY = '\n'.join([
    'ACCESSIBILITY MANAGER (dumpsys accessibility)',
    'currentUserId=0',
    'User state[',
    '     attributes:{id=0, touchExplorationEnabled=false}',
    '     Enabled services:{{dev.kestrel/dev.kestrel.app.KestrelAccessibilityService}, {' + platform_gate.FORWARDER_SERVICE + '}}',
    '     Binding services:{}',
    '     Crashed services:{}',
])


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
    if 'uiautomator' in args:
      return DUMP
    if args[:3] == ('shell', 'dumpsys', 'accessibility'):
      return ACCESSIBILITY
    if args[:4] == ('shell', 'dumpsys', 'activity', 'services'):
      return '  * ServiceRecord{1 u0 x}\n    app=ProcessRecord{2 3:x/u0a1}'
    return ''


def test_the_dump_comes_after_every_forest_read_and_the_services_check(monkeypatch):
  # `uiautomator dump` connects a UiAutomation without FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, so Android unbinds
  # every accessibility service while it runs, and the forwarder's old instance then crashes its process.
  monkeypatch.setattr(platform_gate.time, 'sleep', lambda seconds: None)
  events = []

  result = platform_gate.observe(Env(events), Adb(events))

  assert events == [
      'reset', 'forest', 'shell input keyevent KEYCODE_HOME', 'forest', 'shell dumpsys accessibility',
      f'shell dumpsys activity services {platform_gate.KESTREL_SERVICE}', f'shell dumpsys activity services {platform_gate.FORWARDER_SERVICE}',
      'exec-out uiautomator dump /dev/tty',
  ]
  assert [t['found'] for t in result['trips']] == [2, 2]
  assert [t['labels'] for t in result['trips']] == [2, 2]
  assert result['kestrelBound'] and result['forwarderBound']
  assert result['forwarderState'] == 'enabled=True binding=False crashed=False bound=True'
