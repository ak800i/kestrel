"""Decision 22's platform gate (plan 9B, Task 6): within 10 minutes, the runner's environment connects to kestrel-aw
without AndroidWorld's setup, and a real tree round trip passes with both accessibility services bound: Kestrel's
service and the forwarder, as `dumpsys accessibility` lists them, and `env.reset(go_home=True)` followed by
`env.get_state()` gives a forest that holds the launcher's visible labels as `uiautomator dump` shows them, twice, the
second time after a home press. It prints one JSON line: `passed`, the path, the counts and both services' states.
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

KESTREL_SERVICE = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
FORWARDER_SERVICE = 'com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder'
BOUND = 10 * 60


def bound_services(dump: str) -> set[str]:
  """The services that `dumpsys accessibility` lists as bound, by their full component names."""
  found = set()
  for match in re.finditer(r'Bound services:\{(.*?)\}\s*$', dump, re.MULTILINE | re.DOTALL):
    found.update(re.findall(r'([\w.]+/[\w.$]+)', match.group(1)))
  return {name if '/.' not in name else name.replace('/.', '/' + name.split('/')[0] + '.') for name in found}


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


def round_trip(env: interface.AsyncEnv, adb: forwarder.Adb, home: bool) -> dict[str, Any]:
  if home:
    adb.run('shell', 'input', 'keyevent', 'KEYCODE_HOME')
    time.sleep(2)
  else:
    env.reset(go_home=True)
  state = env.get_state(wait_to_stabilize=True)
  shown = uiautomator_labels(adb.run('exec-out', 'uiautomator', 'dump', '/dev/tty'))
  found = forest_labels(state)
  return {'forestElements': len(state.ui_elements), 'labels': len(shown), 'found': len(shown & found), 'missing': sorted(shown - found)[:10]}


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
    trips = [round_trip(env, adb, home=False), round_trip(env, adb, home=True)]
    services = bound_services(adb.run('shell', 'dumpsys', 'accessibility'))
    result |= {
        'trips': trips,
        'kestrelBound': KESTREL_SERVICE in services,
        'forwarderBound': FORWARDER_SERVICE in services,
    }
    result['passed'] = all(t['labels'] > 0 and t['found'] == t['labels'] for t in trips) and result['kestrelBound'] and result['forwarderBound']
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
