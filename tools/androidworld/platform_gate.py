"""Decision 22's platform gate (plan 9B, Task 6): within 10 minutes, the runner's environment connects to kestrel-aw
without AndroidWorld's setup, :tools:eval sets both accessibility services, and a real tree round trip passes:
`env.reset(go_home=True)` followed by `env.get_state()` gives a forest that holds the launcher's visible labels as
`uiautomator dump` shows them, twice, the second time after a home press. It prints one JSON line: `passed`, the path
and the counts. scripts\\androidworld.ps1 (Invoke-BenchmarkGate) adds both services' states by the scripts' one rule for
an accessibility service's state, since `dumpsys accessibility` names the bound services only by their labels.
"""

from __future__ import annotations

import argparse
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


def round_trips(env: interface.AsyncEnv, adb: forwarder.Adb) -> list[dict[str, Any]]:
  """Both round trips on the launcher's home screen: after `env.reset(go_home=True)`, and after a home press. The
  reference, `uiautomator dump`, comes after both forest reads, because its UiAutomation connects without
  FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, so Android unbinds every accessibility service, the forwarder too, while
  it runs, and a forest read after it may find the forwarder not yet bound again."""
  env.reset(go_home=True)
  states = [env.get_state(wait_to_stabilize=True)]
  adb.run('shell', 'input', 'keyevent', 'KEYCODE_HOME')
  time.sleep(2)
  states.append(env.get_state(wait_to_stabilize=True))
  shown = uiautomator_labels(adb.run('exec-out', 'uiautomator', 'dump', '/dev/tty'))
  trips = []
  for state in states:
    found = forest_labels(state)
    trips.append({'forestElements': len(state.ui_elements), 'labels': len(shown), 'found': len(shown & found), 'missing': sorted(shown - found)[:10]})
  return trips


def gate(args: argparse.Namespace) -> dict[str, Any]:
  adb = forwarder.Adb(args.adb_path, f'emulator-{args.console_port}')
  result: dict[str, Any] = {'passed': False, 'path': args.path}
  env = interface.AsyncAndroidEnv(run_kestrel.controller(args.console_port, args.adb_path, args.grpc_port))
  try:
    # AndroidWorld's controller set the forwarder alone when it connected; :tools:eval sets both services again (decision 9).
    lines: list[str] = []
    code = kestrel_tool.ProcessBridge.from_environment().run(['androidworld', 'services', '--device', adb.serial], lines.append)
    result['services'] = lines[-1] if lines else None
    if code != 0:
      raise RuntimeError(f'androidworld services ended with exit code {code}: {lines[-3:]}')
    trips = round_trips(env, adb)
    result['trips'] = trips
    result['passed'] = all(t['labels'] > 0 and t['found'] == t['labels'] for t in trips)
  finally:
    env.close()
  return result


def main(argv: list[str]) -> int:
  parser = argparse.ArgumentParser(description="Plan 9B's platform gate.")
  parser.add_argument('--console_port', type=int, default=run_kestrel.BENCHMARK_CONSOLE_PORT)
  parser.add_argument('--adb_path', required=True)
  parser.add_argument('--grpc_port', type=int, default=8554)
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
