"""Behaviours 6, 7, 7a and 8 of plan 9B's Task 5: the runner, the harness fingerprint, the instances and the forwarder."""

from __future__ import annotations

import hashlib
import inspect
import json
import os
import shutil
import subprocess
import sys
import types

import pytest
from android_env.components import adb_controller
from android_env.components import config_classes
from android_world import registry
from android_world import suite_utils
from android_world.env import android_world_controller

import fingerprint
import forwarder
import instances
import lifecycle
import run_kestrel
from fakes import FakeBridge, FakeEnv, FakeKestrel, make_task

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def test_the_runner_refuses_every_console_port_but_the_benchmark_avds(capsys):
  assert run_kestrel.main(['--console_port', '5554', '--adb_path', 'adb', '--checkpoint_dir', 'c', '--trial', 't']) == run_kestrel.EXIT_REFUSED
  assert 'REFUSED: AndroidWorld runs on the benchmark AVDs only, whose console ports are 5570, 5572, 5574, not 5554.' in capsys.readouterr().out


def test_the_runner_connects_to_the_grpc_port_that_the_registry_gives_the_benchmark_avd_of_its_console_port(monkeypatch, tmp_path):
  assert run_kestrel.benchmark_grpc_ports() == {5570: 8554, 5572: 8556, 5574: 8558}
  built = []
  monkeypatch.setattr(run_kestrel.forwarder, 'install', lambda adb: None)
  monkeypatch.setattr(run_kestrel, 'controller', lambda port, adb, grpc: built.append((port, grpc)) or 'controller')
  monkeypatch.setattr(run_kestrel.interface, 'AsyncAndroidEnv', lambda controller: types.SimpleNamespace(close=lambda: None))
  monkeypatch.setattr(run_kestrel.env_launcher, 'setup_env', lambda env, emulator_setup, freeze_datetime: None)
  monkeypatch.setattr(run_kestrel.emulator_setup, 'setup_apps', lambda env, adb, folder: [])

  code = run_kestrel.main(['--console_port', '5572', '--adb_path', 'adb', '--checkpoint_dir', str(tmp_path / 'c'), '--trial', str(tmp_path), '--perform_emulator_setup'])

  assert code == run_kestrel.EXIT_DONE
  assert built == [(5572, 8556)]


def test_the_controller_is_get_controllers_at_the_pin_with_the_forwarders_own_install_off(monkeypatch):
  assert hashlib.sha256(inspect.getsource(android_world_controller.get_controller).encode()).hexdigest() == run_kestrel.GET_CONTROLLER_SHA256
  built = {}
  monkeypatch.setattr(run_kestrel.loader, 'load', lambda config: built.setdefault('config', config) and 'env')
  monkeypatch.setattr(android_world_controller, 'AndroidWorldController', lambda env, install_a11y_forwarding_app: built.update(install=install_a11y_forwarding_app) or 'controller')

  assert run_kestrel.controller(5570, r'D:\sdk\adb.exe', 8554) == 'controller'
  launcher = built['config'].simulator.emulator_launcher
  assert (launcher.emulator_console_port, launcher.adb_port, launcher.grpc_port) == (5570, 5571, 8554)
  assert built['config'].simulator.adb_controller.adb_path == r'D:\sdk\adb.exe'
  assert built['install'] is False


def test_the_checkpointer_stops_after_its_new_instances(tmp_path):
  events = []
  ids = iter(f'a{i}' for i in range(50))
  context = lifecycle.AttemptContext(lifecycle.AttemptLedger(str(tmp_path)), lambda: next(ids))
  import kestrel_agent
  import kestrel_tool
  tool = kestrel_tool.KestrelTool(FakeBridge(FakeKestrel(events)), 'emulator-5570', str(tmp_path), context, echo=lambda s: None)
  agent = kestrel_agent.KestrelAgent(FakeEnv(events), tool, context)
  suite = suite_utils.Suite()
  for i in range(12):
    suite[f'T{i:02d}'] = [make_task(f'T{i:02d}', f'Goal {i}.', events)]

  with pytest.raises(lifecycle.StopAfter):
    suite_utils.run(run_kestrel.tracked(suite, context), agent, checkpointer=lifecycle.LifecycleCheckpointer(str(tmp_path / 'c'), context, stop_after=10),
                    process_episodes_fn=lambda *a, **k: None)
  assert sum(1 for e in events if e.startswith('init:')) == 10


# Plan 9B, A91: a part of 20 tasks stopped after its twentieth, the script cold-booted for a batch that had no task, and a
# refused cold boot left the trial open with its captures unjudged.
def test_the_checkpointer_does_not_stop_after_the_suites_last_instance(tmp_path):
  events = []
  ids = iter(f'a{i}' for i in range(50))
  context = lifecycle.AttemptContext(lifecycle.AttemptLedger(str(tmp_path)), lambda: next(ids))
  import kestrel_agent
  import kestrel_tool
  tool = kestrel_tool.KestrelTool(FakeBridge(FakeKestrel(events)), 'emulator-5570', str(tmp_path), context, echo=lambda s: None)
  agent = kestrel_agent.KestrelAgent(FakeEnv(events), tool, context)
  checkpointer = lifecycle.LifecycleCheckpointer(str(tmp_path / 'c'), context, stop_after=10)
  suite = suite_utils.Suite()
  for i in range(10):
    suite[f'T{i:02d}'] = [make_task(f'T{i:02d}', f'Goal {i}.', events)]

  suite_utils.run(run_kestrel.tracked(suite, context), agent, checkpointer=checkpointer, process_episodes_fn=lambda *a, **k: None)
  assert sum(1 for e in events if e.startswith('init:')) == 10

def _inventory(tmp_path):
  root = tmp_path / 'repo'
  (root / 'tools' / 'androidworld' / '.venv').mkdir(parents=True)
  (root / 'tools' / 'androidworld' / '__pycache__').mkdir()
  (root / 'tools' / 'androidworld' / 'kestrel_agent.py').write_text('agent', encoding='utf-8')
  (root / 'tools' / 'androidworld' / 'lock.json').write_text('{}', encoding='utf-8')
  inventory = tmp_path / 'inventory.json'
  inventory.write_text(json.dumps({'files': ['tools/androidworld/*.py', 'tools/androidworld/lock.json'], 'values': ['configuration', 'instances', 'packages']}))
  return root, inventory


def test_a_resumes_fingerprint_names_each_changed_entry_and_ignores_caches_and_generated_files(tmp_path):
  root, inventory = _inventory(tmp_path)
  values = {'configuration': {'model': 'gpt-5'}, 'instances': ['d1'], 'packages': ['numpy==1.26.3']}
  before = fingerprint.parts(str(root), values, str(inventory))

  (root / 'tools' / 'androidworld' / '.venv' / 'x.py').write_text('changed', encoding='utf-8')
  (root / 'tools' / 'androidworld' / '__pycache__' / 'kestrel_agent.cpython-311.pyc').write_bytes(b'\0')
  assert fingerprint.changed(before, fingerprint.parts(str(root), values, str(inventory))) == []

  (root / 'tools' / 'androidworld' / 'kestrel_agent.py').write_text('changed', encoding='utf-8')
  changed = values | {'configuration': {'model': 'claude'}, 'instances': ['d2'], 'packages': ['numpy==2.0.0']}
  assert fingerprint.changed(before, fingerprint.parts(str(root), changed, str(inventory))) == [
      'file:tools/androidworld/kestrel_agent.py', 'value:configuration', 'value:instances', 'value:packages']


def test_the_runner_refuses_a_resume_whose_harness_changed():
  with pytest.raises(run_kestrel.Refused, match='value:configuration'):
    run_kestrel.check_fingerprint({'fingerprint': {'parts': {'value:configuration': 'a'}}}, {'fingerprint': {'parts': {'value:configuration': 'b'}}})
  run_kestrel.check_fingerprint({'fingerprint': {'parts': {'x': 'a'}}}, {'fingerprint': {'parts': {'x': 'a'}}})


SUITE = r"""
import json, sys
sys.path.insert(0, sys.argv[2])
from android_world import registry, suite_utils
import instances
suite = suite_utils.create_suite(registry.TaskRegistry().get_registry('android_world'), n_task_combinations=1, seed=30)
json.dump(instances.persist(suite, sys.argv[1], instances.read_nonces()), open(sys.argv[1] + '/listed.json', 'w'))
"""


def test_instances_survive_a_restart_and_three_independent_suites_agree_with_their_nonces_masked(tmp_path):
  folders = []
  for i in range(3):
    folder = tmp_path / f'trial{i}'
    folder.mkdir()
    subprocess.run([sys.executable, '-c', SUITE, str(folder), HERE], check=True)
    folders.append(folder)
  listed = [json.loads((f / 'listed.json').read_text()) for f in folders]
  assert len(listed[0]) == 116
  assert [i['digest'] for i in listed[0]] == [i['digest'] for i in listed[1]] == [i['digest'] for i in listed[2]]
  for item in listed[0]:
    if item['task'] == 'MarkorCreateFolder':
      assert item['nonces']['folder_name'].startswith('folder_')

  restored = instances.restore(str(folders[0]))
  again = [instances.params(task) for tasks in restored.values() for task in tasks]
  assert again == [i['params'] for i in listed[0]]
  assert instances.find_nonces(listed[0], listed[1]) in ([], [('MarkorCreateFolder', 'folder_name')])


def test_an_undeclared_difference_or_a_nonce_of_another_form_fails():
  nonces = instances.read_nonces()
  with pytest.raises(ValueError, match='MarkorCreateFolder:folder_name'):
    instances.digest('MarkorCreateFolder', {'folder_name': 'not a time'}, nonces)
  a = [{'task': 'X', 'params': {'name': 'a'}}]
  b = [{'task': 'X', 'params': {'name': 'b'}}]
  assert instances.find_nonces(a, b) == [('X', 'name')]


class FakeAdb:
  def __init__(self, installed):
    self.installed = installed
    self.installs = []

  def run(self, *args, timeout=120):
    self.installs.append(args)
    return ''

  def installed_hash(self, package):
    return self.installed


def test_the_locked_forwarder_passes_and_one_changed_by_a_reconnect_aborts(tmp_path, monkeypatch):
  apk = tmp_path / 'fw.apk'
  apk.write_bytes(b'forwarder')
  monkeypatch.setattr(forwarder, 'CACHE', str(tmp_path))
  lock = tmp_path / 'lock.json'
  forwarder.write_lock({'forwarder': {'file': 'fw.apk', 'sha256': forwarder.sha256(str(apk)), 'size': apk.stat().st_size}}, str(lock))
  adb = FakeAdb(forwarder.sha256(str(apk)))

  assert forwarder.install(adb, str(lock)) == forwarder.sha256(str(apk))
  assert adb.installs[0][0] == 'install'

  adb.installed = 'f' * 64
  with pytest.raises(lifecycle.RunAbort):
    forwarder.check(adb, str(lock))
  with pytest.raises(RuntimeError, match='already records the forwarder'):
    forwarder.record(adb, str(lock))


def test_a_fresh_cache_downloads_the_locked_forwarder_and_installs_it_only_when_it_is_the_locked_file(tmp_path, monkeypatch):
  # The bootstrap from a fresh checkout (plan 9B, Task 6) has the lock but no cache.
  served = {'bytes': b'forwarder'}

  def download(url, target):
    assert url == 'https://example.org/fw.apk'
    with open(target, 'wb') as f:
      f.write(served['bytes'])

  monkeypatch.setattr(forwarder, 'CACHE', str(tmp_path / 'cache'))
  monkeypatch.setattr(forwarder, '_download', download)
  lock = tmp_path / 'lock.json'
  digest = hashlib.sha256(b'forwarder').hexdigest()
  forwarder.write_lock({'forwarder': {'file': 'fw.apk', 'url': 'https://example.org/fw.apk', 'sha256': digest, 'size': 9}}, str(lock))
  adb = FakeAdb(digest)

  assert forwarder.install(adb, str(lock)) == digest
  assert len(adb.installs) == 1

  os.remove(tmp_path / 'cache' / 'fw.apk')
  served['bytes'] = b'something else'
  with pytest.raises(lifecycle.RunAbort):
    forwarder.install(adb, str(lock))
  assert len(adb.installs) == 1
  assert not (tmp_path / 'cache' / 'fw.apk').exists()


def test_quiescence_ends_only_a_bridge_process_that_still_runs_and_is_the_eval_tool_with_the_attempt(tmp_path):
  import kestrel_tool
  events = []
  bridge = FakeBridge(FakeKestrel(events))
  context = lifecycle.AttemptContext(lifecycle.AttemptLedger(str(tmp_path)), lambda: 'a1')
  tool = kestrel_tool.KestrelTool(bridge, 'emulator-5570', str(tmp_path), context, echo=lambda s: None)
  other = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)', 'another-program'])
  ours = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)', 'dev.kestrel.eval.MainKt', 'androidworld', 'task', '--attempt', 'a1'])
  try:
    tool.jobs['a1'] = other.pid
    tool.quiesce('a1')
    tool.jobs['a1'] = ours.pid
    tool.quiesce('a1')
    tool.jobs['a1'] = 999_999
    tool.quiesce('a1')
  finally:
    other.kill()
    ours.kill()
  quiesces = [call for call in bridge.calls if call[1] == 'quiesce']
  assert ['--bridge-job' in call for call in quiesces] == [False, True, False]
  assert quiesces[1][quiesces[1].index('--bridge-job') + 1] == str(ours.pid)


def test_a_runner_never_restarts_the_adb_server_that_every_device_of_this_computer_shares(monkeypatch):
  calls = []

  def check_output(command, **kwargs):
    calls.append(command[3:])
    if command[3:4] == ['-s']:
      raise subprocess.CalledProcessError(1, command, output=b'error: device offline')
    return b''

  monkeypatch.setattr(adb_controller.subprocess, 'check_output', check_output)
  monkeypatch.setattr(adb_controller.time, 'sleep', lambda seconds: None)
  controller = adb_controller.AdbController(config_classes.AdbControllerConfig(adb_path='adb', device_name='emulator-5572'))

  with pytest.raises(adb_controller.errors.AdbControllerError):
    controller.execute_command(['shell', 'true'])

  assert not [c for c in calls if 'kill-server' in c or 'start-server' in c]
  assert len([c for c in calls if c[:1] == ['-s']]) == 2
  # The pinned AdbController retries a failed device command once and restarts its server in between, which the runner
  # replaces; a new pin is checked again.
  assert hashlib.sha256(inspect.getsource(adb_controller.AdbController.execute_command).encode()).hexdigest() == run_kestrel.EXECUTE_COMMAND_SHA256
