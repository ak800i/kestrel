"""Decision 22's platform gate (plan 9B, Task 6): within 10 minutes, the runner's environment connects to a benchmark AVD
without AndroidWorld's setup, :tools:eval sets both accessibility services, and a real tree round trip passes:
`env.reset(go_home=True)` followed by `env.get_state()` gives a forest that holds the launcher's visible labels as
`uiautomator dump` shows them, twice, the second time after a home press, with both services bound by the one rule of
service_state, read before the dump. It prints one JSON line: `passed`, the path, the counts and both services' states.
"""

from __future__ import annotations

import argparse
import dataclasses
import json
import re
import sys
import threading
import time
from typing import Any

from android_world.env import interface

import forwarder
import kestrel_tool
import run_kestrel
import service_state

KESTREL_SERVICE = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
FORWARDER_SERVICE = 'com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder'
BOUND = 10 * 60


def uiautomator_labels(xml: str) -> set[str]:
  """The visible texts and content descriptions of a `uiautomator dump`."""
  labels = set(re.findall(r'\btext="([^"]+)"', xml)) | set(re.findall(r'content-desc="([^"]+)"', xml))
  return {label for label in labels if label.strip()}


def forest_labels(state: interface.State) -> set[str]:
  labels = set()
  for element in state.ui_elements:
    for value in (element.text, element.content_description):
      if value and value.strip():
        labels.add(value)
  return labels


def services(adb: forwarder.Adb) -> dict[str, Any]:
  """Both services' states by the one rule of service_state."""
  accessibility = adb.run('shell', 'dumpsys', 'accessibility')
  found: dict[str, Any] = {}
  for key, component in (('kestrel', KESTREL_SERVICE), ('forwarder', FORWARDER_SERVICE)):
    listed = service_state.from_dump(accessibility, component)
    bound = service_state.record_bound(adb.run('shell', 'dumpsys', 'activity', 'services', component))
    state = None if listed is None else dataclasses.replace(listed, bound=bound)
    found[f'{key}Bound'] = state is not None and state.connected
    found[f'{key}State'] = 'its state could not be read' if state is None else str(state)
  return found


def observe(env: interface.AsyncEnv, adb: forwarder.Adb) -> dict[str, Any]:
  """Both round trips on the launcher's home screen, after `env.reset(go_home=True)` and after a home press, then both
  services' states, and only then the reference, `uiautomator dump`: its UiAutomation connects without
  FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, so Android unbinds every accessibility service while it runs, and the
  forwarder's old instance then crashes its process (getWindows on a destroyed service)."""
  env.reset(go_home=True)
  states = [env.get_state(wait_to_stabilize=True)]
  adb.run('shell', 'input', 'keyevent', 'KEYCODE_HOME')
  time.sleep(2)
  states.append(env.get_state(wait_to_stabilize=True))
  result = services(adb)
  shown = uiautomator_labels(adb.run('exec-out', 'uiautomator', 'dump', '/dev/tty'))
  trips = []
  for state in states:
    found = forest_labels(state)
    trips.append({'forestElements': len(state.ui_elements), 'labels': len(shown), 'found': len(shown & found), 'missing': sorted(shown - found)[:10]})
  return {'trips': trips} | result

def gate(args: argparse.Namespace) -> dict[str, Any]:
  adb = forwarder.Adb(args.adb_path, f'emulator-{args.console_port}')
  result: dict[str, Any] = {'passed': False, 'path': args.path}
  grpc_ports = run_kestrel.benchmark_grpc_ports()
  if args.console_port not in grpc_ports:
    raise RuntimeError(f'the console port {args.console_port} is not one of the benchmark AVDs, {sorted(grpc_ports)}')
  env = interface.AsyncAndroidEnv(run_kestrel.controller(args.console_port, args.adb_path, grpc_ports[args.console_port]))
  try:
    # AndroidWorld's controller set the forwarder alone when it connected; :tools:eval sets both services again (decision 9).
    lines: list[str] = []
    code = kestrel_tool.ProcessBridge.from_environment().run(['androidworld', 'services', '--device', adb.serial], lines.append)
    result['services'] = lines[-1] if lines else None
    if code != 0:
      raise RuntimeError(f'androidworld services ended with exit code {code}: {lines[-3:]}')
    result |= observe(env, adb)
    trips = result['trips']
    result['passed'] = all(t['labels'] > 0 and t['found'] == t['labels'] for t in trips) and result['kestrelBound'] and result['forwarderBound']
  finally:
    env.close()
  return result


def main(argv: list[str]) -> int:
  parser = argparse.ArgumentParser(description="Plan 9B's platform gate.")
  parser.add_argument('--console_port', type=int, required=True)
  parser.add_argument('--adb_path', required=True)
  parser.add_argument('--path', default='native')
  parser.add_argument('--out')
  args = parser.parse_args(argv)
  outcome: dict[str, Any] = {'passed': False, 'path': args.path, 'reason': f'the gate did not finish within {BOUND} s'}

  def body() -> None:
    nonlocal outcome
    try:
      outcome = gate(args)
    except Exception as e:  # pylint: disable=broad-exception-caught
      outcome = {'passed': False, 'path': args.path, 'reason': f'{type(e).__name__}: {e}'}

  worker = threading.Thread(target=body, daemon=True)
  worker.start()
  worker.join(BOUND)
  print(json.dumps(outcome, sort_keys=True))
  if args.out:
    with open(args.out, 'w', encoding='utf-8', newline='\n') as f:
      json.dump(outcome, f, sort_keys=True)
      f.write('\n')
  return 0 if outcome['passed'] else 1


if __name__ == '__main__':
  sys.exit(main(sys.argv[1:]))
