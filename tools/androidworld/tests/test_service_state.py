"""The state of an accessibility service in `dumpsys accessibility`, by the rule of the scripts and the device tests (plan
9B, Task 6): every reader is tested with the same sample dumps."""

from __future__ import annotations

import os

import pytest

import service_state

KESTREL = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
DUMPS = os.path.join(os.path.dirname(__file__), '..', '..', '..', 'app', 'src', 'testDebug', 'resources', 'accessibility-dumps')


def cases():
  with open(os.path.join(DUMPS, 'cases.tsv'), encoding='utf-8') as f:
    return [line.rstrip('\n').split('\t') for line in f if line.strip() and not line.startswith('#')]


@pytest.mark.parametrize('name,expected', cases())
def test_every_sample_dump_gives_the_state_of_the_shared_cases(name, expected):
  with open(os.path.join(DUMPS, name), encoding='utf-8') as f:
    state = service_state.from_dump(f.read(), KESTREL)

  shown = 'unreadable' if state is None else f'enabled={state.enabled} binding={state.binding} crashed={state.crashed}'.lower()
  assert shown == expected


def test_a_service_is_bound_when_its_record_runs_in_a_process():
  assert service_state.record_bound('  * ServiceRecord{3 u0 dev.kestrel/.app.KestrelAccessibilityService}\n    app=ProcessRecord{9 1234:dev.kestrel/u0a1}')
  assert not service_state.record_bound('  * ServiceRecord{3 u0 dev.kestrel/.app.KestrelAccessibilityService}\n    app=null')


def test_a_connected_service_is_enabled_bound_and_neither_binding_nor_crashed():
  assert service_state.State(True, False, False, True).connected
  assert not service_state.State(True, False, True, True).connected
  assert not service_state.State(True, True, False, True).connected
  assert not service_state.State(True, False, False, False).connected
