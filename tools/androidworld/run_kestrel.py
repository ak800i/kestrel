"""Kestrel's runner of AndroidWorld (plan 9B, decision 15): what `run.py`'s `_main` does, with AndroidWorld's own
functions, and four differences, each through a public parameter or class: it builds `KestrelAgent`; it takes the adb
path and the console port from the script (and refuses every port but the benchmark AVDs', with the gRPC port that the
registry of the test AVDs gives the AVD of that port); it builds the controller as `get_controller` does but with
`install_a11y_forwarding_app=False`, installing the locked forwarder itself (decision 13); and it passes
`LifecycleCheckpointer`, which enforces the attempt's lifecycle (decision 24). Beyond those, its android_env never
restarts the adb server (`keep_shared_adb_server`), which every device of this computer and every capture's
`adb reverse` share. It persists the trial's instances before the first task and restores them on every resume (R2-5), writes the AndroidWorld part of the trial's
manifest with the harness fingerprint, and refuses a resume whose fingerprint changed, naming each changed part. Its
setup runs AndroidWorld's app setup through `emulator_setup`, which keeps the app snapshots where a boot keeps them.

Exit codes: 0 when the suite is done, 3 when an app's setup failed (`emulator_setup`), 10 when it stopped after
`--stop_after` new instances with an instance left (the script cold-boots kestrel-aw and resumes), 21 after an abort
(`abort.json`), 2 for a refusal before any task.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
import uuid
from typing import Any

from android_env import loader
from android_env.components import adb_controller
from android_env.components import config_classes
from android_world import constants
from android_world import registry
from android_world import suite_utils
from android_world.env import android_world_controller
from android_world.env import env_launcher
from android_world.env import interface

import emulator_setup
import fingerprint
import forwarder
import instances
import kestrel_agent
import kestrel_tool
import lifecycle

EXIT_DONE = 0
EXIT_REFUSED = 2
EXIT_SETUP_FAILED = 3
EXIT_STOPPED = 10
EXIT_ABORT = 21
TASKS = 'tasks.jsonl'
# Written once the runner is connected and AndroidWorld's adb root is done, so that the script closes its watch notice.
CONNECTED = 'connected.json'
MANIFEST = 'manifest.json'
HERE = os.path.dirname(os.path.abspath(__file__))

# The SHA-256 of ndroid_world_controller.get_controller's source at the pin, which controller follows.
GET_CONTROLLER_SHA256 = '54672e3bb2cd11d66ddd3f0fd82c041fd46e391c000e5eb35926a7b218a38902'
ROOT = os.path.dirname(os.path.dirname(HERE))
# The SHA-256 of android_env's AdbController.execute_command at the pin, which retries a failed device command after its
# _restart_server; test_runner ties keep_shared_adb_server to it.
EXECUTE_COMMAND_SHA256 = '1ee3b89f0e6c51e9d917f8ba37b9df0f5b4c4c91a6f27910c435e813fb595018'
# The registry of the test AVDs, which the scripts and :tools:eval read too.
TEST_AVDS = os.path.join(ROOT, 'scripts', 'lib', 'test-avds.json')
# The app snapshots of AndroidWorld's setup, which every task restores, in a folder that a boot keeps (amendment A40).
emulator_setup.use_snapshot_folder()


class Refused(Exception):
  pass


def keep_shared_adb_server(controller: adb_controller.AdbController, timeout: float | None = None) -> None:
  """What android_env's retry of a failed device command does instead of restarting the adb server: it waits. That server
  is this computer's one, which every device, every other run and every capture's adb reverse use, so its restart broke
  the captures of the benchmark AVDs beside it (24 December 2026)."""
  del controller, timeout
  time.sleep(2.0)


adb_controller.AdbController._restart_server = keep_shared_adb_server  # pylint: disable=protected-access


def benchmark_grpc_ports() -> dict[int, int]:
  """The gRPC port of each benchmark AVD of the registry (kestrel-aw and its clones), by its fixed console port."""
  with open(TEST_AVDS, encoding='utf-8') as f:
    avds = json.load(f)['avds']
  return {a['port']: a['grpcPort'] for a in avds if a['role'] == 'benchmark'}


def controller(console_port: int, adb_path: str, grpc_port: int) -> android_world_controller.AndroidWorldController:
  """The controller as `android_world_controller.get_controller` builds it at the pin, with the forwarder's own install
  off (decision 13); `test_runner` ties this construction to `get_controller`'s source by its hash."""
  emulator_launcher = config_classes.EmulatorLauncherConfig(emulator_console_port=console_port, adb_port=console_port + 1, grpc_port=grpc_port)
  if hasattr(emulator_launcher, 'connect_to_existing'):
    setattr(emulator_launcher, 'connect_to_existing', True)
  config = config_classes.AndroidEnvConfig(
      task=config_classes.FilesystemTaskConfig(path=android_world_controller._write_default_task_proto()),  # pylint: disable=protected-access
      simulator=config_classes.EmulatorConfig(emulator_launcher=emulator_launcher, adb_controller=config_classes.AdbControllerConfig(adb_path=adb_path)),
  )
  return android_world_controller.AndroidWorldController(loader.load(config), install_a11y_forwarding_app=False)


class _Instance:
  """A task instance of the suite that tells the attempt's context which instance begins, then is the instance itself."""

  def __init__(self, task: Any, name: str, context: lifecycle.AttemptContext):
    object.__setattr__(self, '_task', task)
    object.__setattr__(self, '_name', name)
    object.__setattr__(self, '_context', context)

  def initialize_task(self, env: interface.AsyncEnv) -> None:
    self._context.begin(self._task.name, self._name)
    self._task.initialize_task(env)
    emulator_setup.restore_external_assets(env, self._task.app_names)

  def __getattr__(self, attribute: str) -> Any:
    return getattr(self._task, attribute)

  def __setattr__(self, attribute: str, value: Any) -> None:
    setattr(self._task, attribute, value)


def tracked(suite: suite_utils.Suite, context: lifecycle.AttemptContext) -> suite_utils.Suite:
  out = suite_utils.Suite()
  for name, tasks in suite.items():
    out[name] = [_Instance(task, f'{name}_{i}', context) for i, task in enumerate(tasks)]
  for attribute, value in vars(suite).items():
    setattr(out, attribute, value)
  return out


def read_json(path: str) -> dict[str, Any]:
  with open(path, encoding='utf-8') as f:
    return json.load(f)


def write_json(path: str, value: Any) -> None:
  partial = path + '.partial'
  with open(partial, 'w', encoding='utf-8', newline='\n') as f:
    json.dump(value, f, indent=2, sort_keys=True)
    f.write('\n')
  os.replace(partial, path)


def suite_of(args: argparse.Namespace, trial: str) -> tuple[suite_utils.Suite, list[dict[str, Any]]]:
  """The trial's suite: restored from its instances on a resume, created and persisted before its first task otherwise."""
  if os.path.exists(os.path.join(trial, instances.PICKLE)):
    return instances.restore(trial), instances.listed(trial)
  tasks = args.tasks.split(',') if args.tasks else None
  created = suite_utils.create_suite(registry.TaskRegistry().get_registry(registry.TaskRegistry.ANDROID_WORLD_FAMILY),
                                     n_task_combinations=args.n_task_combinations, seed=args.task_random_seed, tasks=tasks)
  created.suite_family = registry.TaskRegistry.ANDROID_WORLD_FAMILY
  return created, instances.persist(created, trial, instances.read_nonces())


def manifest_part(args: argparse.Namespace, trial: str, listed: list[dict[str, Any]], manifest: dict[str, Any]) -> dict[str, Any]:
  """The AndroidWorld part of the manifest and the harness fingerprint (decision 21)."""
  toolchain = read_json(os.path.join(HERE, 'toolchain.json'))
  lock = forwarder.read_lock()
  values = {
      'androidWorldArchive': toolchain['androidWorld']['sha256'],
      'forwarder': lock.get('forwarder', {}).get('sha256'),
      'kestrelApk': manifest['kestrel']['apkSha256'],
      'packages': fingerprint.installed_packages(),
      'configuration': manifest['kestrel'],
      'instances': [i['digest'] for i in listed],
  }
  parts = fingerprint.parts(ROOT, values)
  return {
      'androidWorld': {
          'commit': toolchain['androidWorld']['commit'],
          'seed': args.task_random_seed,
          'nTaskCombinations': args.n_task_combinations,
          'tasks': [{'task': i['task'], 'instance': i['instance'], 'digest': i['digest'], 'budget': i.get('budget')} for i in listed],
          'apps': lock.get('apps', []),
          'forwarder': lock.get('forwarder'),
      },
      'fingerprint': {'sha256': fingerprint.total(parts), 'parts': parts},
  }


def check_fingerprint(manifest: dict[str, Any], part: dict[str, Any]) -> None:
  before = manifest.get('fingerprint')
  if before is None:
    return
  changed = fingerprint.changed(before['parts'], part['fingerprint']['parts'])
  if changed:
    raise Refused('the harness changed since the trial began: ' + ', '.join(changed))


def recover(context: lifecycle.AttemptContext, tool: kestrel_tool.KestrelTool) -> None:
  """Before any task of a resume (decision 24): recovery's answer for every attempt that stopped at `delivering`, and the
  quiescence of every attempt that has no `evaluated`."""
  for attempt, entries in context.ledger.attempts().items():
    phases = [e.phase for e in entries]
    if 'evaluated' in phases:
      continue
    context.task, context.instance, context.attempt = entries[0].task, entries[0].instance, attempt
    if phases[-1] == 'delivering':
      answer = tool.attempt_state(attempt)
      context.recovery[attempt] = answer
      if answer == lifecycle.ACCEPTED:
        context.phase('started', recovered=True)
    if 'delivering' in phases:
      tool.quiesce(attempt)
    keep, reason = lifecycle.retryable(context.ledger.phases(attempt), context.recovery.get(attempt))
    if keep:
      context.phase('evaluated', score=None, retryable=True, kind='not-delivered', reason=reason)
  context.task = context.instance = context.attempt = None


def task_line(context: lifecycle.AttemptContext, agent: kestrel_agent.KestrelAgent, trial: str):
  """The runner's `tasks.jsonl` writer, called after each saved instance."""
  def write(episode: dict[str, Any], instance: str) -> None:
    attempt = context.attempt if context.instance == instance else None
    line = agent.lines.get(attempt) if attempt else None
    phases = context.ledger.phases(attempt) if attempt else []
    excluded = episode.get(constants.EpisodeConstants.EXCEPTION_INFO) is not None
    reason = (lifecycle.retryable(phases, context.recovery.get(attempt))[1] if attempt else 'no attempt began') if excluded else None
    aux = episode.get(constants.EpisodeConstants.AUX_DATA)
    record = {
        'task': episode.get(constants.EpisodeConstants.TASK_TEMPLATE),
        'instance': instance,
        'attempt': attempt,
        'goal': episode.get(constants.EpisodeConstants.GOAL),
        'budget': context.budgets.get(attempt),
        'score': lifecycle.score(episode),
        'phase': phases[-1] if phases else None,
        'retryable': excluded,
        'reason': reason,
        'failure': aux.get('kestrel_failure') if isinstance(aux, dict) else None,
        'line': line,
    }
    with open(os.path.join(trial, TASKS), 'a', encoding='utf-8', newline='\n') as f:
      f.write(json.dumps(record, sort_keys=True, default=str) + '\n')
      f.flush()
      os.fsync(f.fileno())
  return write


def parse(argv: list[str]) -> argparse.Namespace:
  parser = argparse.ArgumentParser(description='Kestrel on AndroidWorld (plan 9B).')
  parser.add_argument('--console_port', type=int, required=True)
  parser.add_argument('--adb_path', required=True)
  parser.add_argument('--checkpoint_dir', required=True)
  parser.add_argument('--trial', required=True)
  parser.add_argument('--tasks')
  parser.add_argument('--n_task_combinations', type=int, default=1)
  parser.add_argument('--task_random_seed', type=int, default=30)
  parser.add_argument('--perform_emulator_setup', action='store_true')
  parser.add_argument('--stop_after', type=int)
  parser.add_argument('--after_abort')
  return parser.parse_args(argv)


def main(argv: list[str]) -> int:
  args = parse(argv)
  grpc_ports = benchmark_grpc_ports()
  if args.console_port not in grpc_ports:
    ports = ', '.join(str(p) for p in sorted(grpc_ports))
    print(f'REFUSED: AndroidWorld runs on the benchmark AVDs only, whose console ports are {ports}, not {args.console_port}.')
    return EXIT_REFUSED
  trial = os.path.abspath(args.trial)
  os.makedirs(trial, exist_ok=True)
  abort = os.path.join(trial, lifecycle.ABORT)
  if os.path.exists(abort) and not args.after_abort:
    print(f'REFUSED: the trial aborted ({read_json(abort)["reason"]}); resume it only with --after_abort <reviewed reason>.')
    return EXIT_REFUSED
  serial = f'emulator-{args.console_port}'
  adb = forwarder.Adb(args.adb_path, serial)
  forwarder.install(adb)
  env = interface.AsyncAndroidEnv(controller(args.console_port, args.adb_path, grpc_ports[args.console_port]))
  try:
    failed = emulator_setup.setup_apps(env, adb, trial) if args.perform_emulator_setup else []
    env_launcher.setup_env(env, emulator_setup=False, freeze_datetime=True)
    write_json(os.path.join(trial, CONNECTED), {'serial': serial})
    if failed:
      print(f'SETUP FAILED: the setup of {", ".join(failed)} failed; what the screen showed is in {emulator_setup.EVIDENCE}.')
      return EXIT_SETUP_FAILED
    if args.perform_emulator_setup and not args.tasks:
      print('AndroidWorld\'s setup is done.')
      return EXIT_DONE
    return run(args, trial, env, adb, serial)
  finally:
    env.close()


def run(args: argparse.Namespace, trial: str, env: interface.AsyncEnv, adb: forwarder.Adb, serial: str) -> int:
  manifest_path = os.path.join(trial, MANIFEST)
  manifest = read_json(manifest_path)
  suite, listed = suite_of(args, trial)
  for item in listed:
    item['budget'] = suite_utils._allocate_step_budget(suite[item['task']][item['instance']].complexity)  # pylint: disable=protected-access
  try:
    part = manifest_part(args, trial, listed, manifest)
    check_fingerprint(manifest, part)
  except Refused as e:
    print(f'REFUSED: {e}')
    return EXIT_REFUSED
  write_json(manifest_path, manifest | part)
  ledger = lifecycle.AttemptLedger(trial)
  context = lifecycle.AttemptContext(ledger, lambda: uuid.uuid4().hex)
  tool = kestrel_tool.KestrelTool(kestrel_tool.ProcessBridge.from_environment(), serial, trial, context)
  agent = kestrel_agent.KestrelAgent(env, _Budgeted(tool, context), context)
  checkpointer = lifecycle.LifecycleCheckpointer(args.checkpoint_dir, context, args.stop_after, on_saved=task_line(context, agent, trial))
  try:
    recover(context, tool)
    forwarder.check(adb)
    suite_utils.run(tracked(suite, context), agent, checkpointer=checkpointer)
  except lifecycle.StopAfter as stop:
    print(f'STOPPED after {stop}; the script cold-boots kestrel-aw and resumes.')
    return EXIT_STOPPED
  except lifecycle.RunAbort as e:
    lifecycle.write_abort(trial, str(e), context.attempt)
    print(f'ABORT: {e}')
    return EXIT_ABORT
  return EXIT_DONE


class _Budgeted:
  """The tool, recording each attempt's budget for `tasks.jsonl`."""

  def __init__(self, tool: kestrel_tool.KestrelTool, context: lifecycle.AttemptContext):
    self._tool = tool
    self._context = context

  def run_task(self, goal: str, budget: int, attempt: str) -> dict[str, Any]:
    self._context.budgets[attempt] = budget
    return self._tool.run_task(goal, budget, attempt)

  def quiesce(self, attempt: str) -> int:
    return self._tool.quiesce(attempt)


if __name__ == '__main__':
  sys.exit(main(sys.argv[1:]))
