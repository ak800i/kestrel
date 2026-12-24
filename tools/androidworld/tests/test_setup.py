"""AndroidWorld's setup on kestrel-aw (plan 9B, Task 6, B6; amendment A40): where its snapshots live, the setup of the
apps whose setup at the pin does not fit the image, and a setup that fails when an app's setup failed."""

from __future__ import annotations

import hashlib
import inspect
import json
import types

import pytest
from android_world.env import adb_utils
from android_world.env import device_constants
from android_world.env import tools
from android_world.env.setup_device import apps
from android_world.env.setup_device import setup
from android_world.utils import app_snapshot
from android_world.utils import file_utils

import emulator_setup
import lifecycle
import run_kestrel


def source_hash(function) -> str:
  return hashlib.sha256(inspect.getsource(function).encode()).hexdigest()


def test_the_functions_that_the_setup_follows_are_those_of_the_pin():
  assert source_hash(setup.setup_apps) == emulator_setup.SETUP_APPS_SHA256
  assert source_hash(setup.setup_app) == emulator_setup.SETUP_APP_SHA256
  assert source_hash(apps.ContactsApp.setup) == emulator_setup.CONTACTS_SETUP_SHA256
  assert source_hash(apps.OpenTracksApp.setup) == emulator_setup.OPEN_TRACKS_SETUP_SHA256
  assert {app.__name__: source_hash(app.setup) for app in emulator_setup.GRANTED_BY_DIALOG} == emulator_setup.DIALOG_SETUP_SHA256


def test_the_runner_keeps_the_snapshots_in_a_folder_that_androids_boot_keeps():
  assert run_kestrel.emulator_setup is emulator_setup
  for path in (device_constants.SNAPSHOT_DATA, app_snapshot._snapshot_path('clock')):  # pylint: disable=protected-access
    assert path.startswith('/data/local/tmp/'), path


class Adb:
  def __init__(self):
    self.calls = []

  def capture(self, *args):
    self.calls.append(args)
    return b'png'


class Env:
  def __init__(self, texts):
    self.controller = types.SimpleNamespace(get_ui_elements=lambda: [types.SimpleNamespace(text=t, content_description=None) for t in texts])


@pytest.mark.parametrize('copy_succeeds', [True, False])
def test_task_restore_reinstates_a_missing_external_map_or_stops_before_the_goal(monkeypatch, tmp_path, copy_succeeds):
  app = apps.OsmAndApp
  name, = app.MAP_NAMES
  remote = app.DEVICE_MAPS_PATH + name
  local = tmp_path / name
  local.write_bytes(b'locked map')
  digest = hashlib.sha256(local.read_bytes()).hexdigest()
  monkeypatch.setattr(emulator_setup.forwarder, 'read_lock', lambda: {'apps': [{'file': name, 'sha256': digest}]})
  monkeypatch.setenv('KESTREL_APP_CACHE', str(tmp_path))
  monkeypatch.setattr(apps, 'download_app_data', lambda filename: pytest.fail('A trial must not download app data'))
  files = {}
  copies = []

  def copy(source, target, controller):
    copies.append((source, target))
    files[target] = digest if copy_succeeds else 'wrong'

  def answer(env, *words):
    # The device's shell: sha256sum of a missing file ends with exit code 1, which fails the adb request.
    command, path, *rest = words
    assert command == 'sha256sum'
    if path in files:
      return f'{files[path]}  {path}'
    if rest[-2:] != ['||', 'true']:
      raise adb_utils.errors.AdbControllerError(f'sha256sum: {path}: No such file or directory')
    return ''

  monkeypatch.setattr(file_utils, 'copy_file_to_device', copy)
  monkeypatch.setattr(adb_utils, 'check_ok', lambda *args: None)
  monkeypatch.setattr(emulator_setup, '_answer', answer)
  monkeypatch.setattr(emulator_setup, '_shell', lambda *args: None)
  task = types.SimpleNamespace(name='test', app_names=(app.app_name,), initialize_task=lambda env: None)
  context = types.SimpleNamespace(begin=lambda *args: None)
  instance = run_kestrel._Instance(task, 'test_0', context)
  if copy_succeeds:
    instance.initialize_task(Env([]))
    instance.initialize_task(Env([]))
    assert files.get(remote) == digest
    assert copies == [(str(local), remote)]
  else:
    with pytest.raises(lifecycle.RunAbort, match=name):
      instance.initialize_task(Env([]))


def test_an_app_whose_setup_fails_twice_is_recorded_with_its_screen_and_the_setup_names_it(monkeypatch, tmp_path):
  done = []

  class Good:
    app_name = 'good'

    @classmethod
    def setup(cls, env):
      done.append('good')

  class Slow:
    app_name = 'slow'

    @classmethod
    def setup(cls, env):
      done.append('slow')
      if done.count('slow') == 1:
        raise ValueError('Target text "Accept & continue" not found.')

  class Bad:
    app_name = 'open bad'

    @classmethod
    def setup(cls, env):
      raise ValueError('Target text "OK" not found.')

  monkeypatch.setattr(setup, '_APPS', (Good, Slow, Bad))
  monkeypatch.setattr(setup, 'maybe_install_app', lambda app, env: done.append(f'install:{app.app_name}'))
  monkeypatch.setattr(app_snapshot, 'save_snapshot', lambda name, controller: done.append(f'snapshot:{name}'))
  monkeypatch.setattr(adb_utils, 'press_home_button', lambda controller: None)
  monkeypatch.setattr(adb_utils, 'set_root_if_needed', lambda controller: None)
  adb = Adb()

  failed = emulator_setup.setup_apps(Env(['Clipper', 'OK']), adb, str(tmp_path))

  assert failed == ['open bad']
  assert done == ['install:good', 'good', 'snapshot:good', 'install:slow', 'slow', 'slow', 'snapshot:slow', 'install:open bad', 'snapshot:open bad']
  evidence = tmp_path / 'setup-failures'
  assert sorted(p.name for p in evidence.iterdir()) == ['open-bad-1.json', 'open-bad-1.png', 'open-bad-2.json', 'open-bad-2.png', 'slow-1.json', 'slow-1.png']
  record = json.loads((evidence / 'open-bad-2.json').read_text(encoding='utf-8'))
  assert record == {'app': 'open bad', 'attempt': 2, 'error': 'Target text "OK" not found.', 'texts': ['Clipper', 'OK']}
  assert (evidence / 'open-bad-2.png').read_bytes() == b'png'
  assert adb.calls == [('exec-out', 'screencap', '-p')] * 3


def test_the_runners_setup_ends_with_its_own_exit_code_when_an_apps_setup_failed(monkeypatch, tmp_path, capsys):
  closed = []
  monkeypatch.setattr(run_kestrel.forwarder, 'install', lambda adb: None)
  monkeypatch.setattr(run_kestrel, 'controller', lambda port, adb, grpc: 'controller')
  monkeypatch.setattr(run_kestrel.interface, 'AsyncAndroidEnv', lambda controller: types.SimpleNamespace(close=lambda: closed.append(True)))
  monkeypatch.setattr(run_kestrel.env_launcher, 'setup_env', lambda env, emulator_setup, freeze_datetime: None)
  monkeypatch.setattr(emulator_setup, 'setup_apps', lambda env, adb, folder: ['chrome', 'clipper'])

  code = run_kestrel.main(['--console_port', '5570', '--adb_path', 'adb', '--checkpoint_dir', str(tmp_path / 'c'), '--trial', str(tmp_path), '--perform_emulator_setup'])

  assert code == run_kestrel.EXIT_SETUP_FAILED
  assert 'SETUP FAILED: the setup of chrome, clipper failed' in capsys.readouterr().out
  assert closed == [True]


def test_an_app_whose_dialog_does_not_come_because_its_grant_already_holds_is_set_up(monkeypatch, tmp_path):
  done = []
  holds = {'held': True, 'missing': False}

  def app(name):
    class App:
      app_name = name

      @classmethod
      def setup(cls, env):
        done.append(name)
        raise ValueError('Target text "Allow access to manage all files" not found.')
    return App

  held, missing = app('held'), app('missing')
  monkeypatch.setattr(setup, '_APPS', (held, missing))
  monkeypatch.setattr(emulator_setup, 'GRANTED_BY_DIALOG', {held: lambda env: holds['held'], missing: lambda env: holds['missing']})
  monkeypatch.setattr(setup, 'maybe_install_app', lambda app, env: None)
  monkeypatch.setattr(app_snapshot, 'save_snapshot', lambda name, controller: None)
  monkeypatch.setattr(adb_utils, 'press_home_button', lambda controller: None)
  monkeypatch.setattr(adb_utils, 'set_root_if_needed', lambda controller: None)

  failed = emulator_setup.setup_apps(Env([]), Adb(), str(tmp_path))

  assert failed == ['missing']
  assert done == ['held', 'missing', 'missing']


def test_the_grants_that_dialogs_give_are_read_from_android(monkeypatch):
  answers = {
      ('shell', 'appops', 'get', 'net.gsantner.markor', 'MANAGE_EXTERNAL_STORAGE'): 'MANAGE_EXTERNAL_STORAGE: allow',
      ('shell', 'appops', 'get', 'org.videolan.vlc', 'MANAGE_EXTERNAL_STORAGE'): 'MANAGE_EXTERNAL_STORAGE: default',
      ('shell', 'dumpsys', 'role'): 'roles=[\n      {\n        name=android.app.role.DIALER\n        holders=com.google.android.dialer\n      }\n      {\n        name=android.app.role.SMS\n        holders=com.simplemobiletools.smsmessenger\n      }\n]',
  }
  monkeypatch.setattr(adb_utils, 'issue_generic_request', lambda words, controller: types.SimpleNamespace(
      generic=types.SimpleNamespace(output=answers.get(tuple(words), '').encode())))
  env = types.SimpleNamespace(controller=None)

  assert emulator_setup.GRANTED_BY_DIALOG[apps.MarkorApp](env)
  assert not emulator_setup.GRANTED_BY_DIALOG[apps.VlcApp](env)
  assert emulator_setup.GRANTED_BY_DIALOG[apps.SimpleSMSMessengerApp](env)
  assert not emulator_setup.GRANTED_BY_DIALOG[apps.SimpleGalleryProApp](env)


@pytest.fixture
def device(monkeypatch):
  """AndroidWorld's adb calls, recorded instead of sent."""
  calls = []
  monkeypatch.setattr(adb_utils, 'clear_app_data', lambda package, controller: calls.append(('clear', package)))
  monkeypatch.setattr(adb_utils, 'launch_app', lambda name, controller: calls.append(('launch', name)))
  monkeypatch.setattr(adb_utils, 'close_app', lambda name, controller: calls.append(('close', name)))
  monkeypatch.setattr(adb_utils, 'grant_permissions', lambda package, permission, controller: calls.append(('grant', package, permission)))
  monkeypatch.setattr(adb_utils, 'issue_generic_request', lambda words, controller: calls.append(tuple(words)) or 'ok')
  monkeypatch.setattr(adb_utils, 'check_ok', lambda response, message='': None)
  monkeypatch.setattr(emulator_setup.time, 'sleep', lambda seconds: None)
  monkeypatch.setattr(tools, 'AndroidToolController', lambda env: types.SimpleNamespace(click_element=lambda text: calls.append(('click', text))))
  return calls


def test_contacts_onboarding_is_skipped_and_its_notifications_are_denied_as_two_dont_allows_leave_them(device):
  emulator_setup.ON_THIS_IMAGE[apps.ContactsApp](types.SimpleNamespace(controller=None))

  package = 'com.google.android.contacts'
  assert device == [
      ('clear', package), ('launch', 'contacts'), ('click', 'Skip'), ('close', 'contacts'),
      ('shell', 'pm', 'revoke', package, 'android.permission.POST_NOTIFICATIONS'),
      ('shell', 'pm', 'set-permission-flags', package, 'android.permission.POST_NOTIFICATIONS', 'user-set', 'user-fixed'),
  ]


def test_open_tracks_gets_the_grants_of_the_pin_and_its_nearby_devices_allowed_without_a_dialog(device):
  emulator_setup.ON_THIS_IMAGE[apps.OpenTracksApp](types.SimpleNamespace(controller=None))

  package = 'de.dennisguse.opentracks'
  grants = [c[2].removeprefix('android.permission.') for c in device if c[0] == 'grant' and c[1] == package]
  assert grants == ['ACCESS_COARSE_LOCATION', 'ACCESS_FINE_LOCATION', 'POST_NOTIFICATIONS', 'BLUETOOTH_SCAN', 'BLUETOOTH_CONNECT']
  assert not [c for c in device if c[0] == 'click']
