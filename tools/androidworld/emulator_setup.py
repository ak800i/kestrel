"""AndroidWorld's app setup (plan 9B, decision 27, B6), as `setup.setup_apps` and `setup.setup_app` do it at the pin, with
three differences (amendment A40):

* the app snapshots that the setup takes live in `SNAPSHOT_DATA`, under `/data/local/tmp`, because Android's package
  manager deletes AndroidWorld's own folder `/data/data/android_world` at every boot ("Package android_world is unknown"),
  and the benchmark cold-boots kestrel-aw after the setup and every ten tasks (decision 4);
* the apps whose setup at the pin does not fit kestrel-aw's image get that setup with the image's own steps (`ON_THIS_IMAGE`):
  the same onboarding, and the answers that AndroidWorld gives their permission dialogs set through the package manager,
  as AndroidWorld itself sets its other apps' permissions;
* an app whose setup ends with a grant's dialog that does not come, because the grant already holds from an earlier setup,
  counts as set up when its grant holds (`GRANTED_BY_DIALOG`);
* an app whose setup fails is recorded with what the screen showed then (its elements' texts and a screenshot) and set up
  once more from its start, and the setup fails when any app's second setup failed, where AndroidWorld only logs a
  warning.

`test_setup` ties each function that this module follows to its source at the pin by its SHA-256.
"""

from __future__ import annotations

import json
import os
import time
from typing import Any, Callable

from android_world.env import adb_utils
from android_world.env import device_constants
from android_world.env import interface
from android_world.env import tools
from android_world.env.setup_device import apps
from android_world.env.setup_device import setup
from android_world.utils import app_snapshot
from android_world.utils import file_utils

import forwarder
import lifecycle

# Where the app snapshots live: a folder that a boot keeps (amendment A40).
SNAPSHOT_DATA = '/data/local/tmp/android_world/snapshots'
EVIDENCE = 'setup-failures'
# An app's setup runs from its start once more after a failure: its first launch after a boot, compiled and drawn by the
# software renderer, can outlast the 2 s and 10 s that AndroidWorld's clicks wait (amendment A40).
ATTEMPTS = 2

# The SHA-256 of each function at the pin that this module follows or replaces.
SETUP_APPS_SHA256 = '2956144232dd38502dc1634bf4d3ab835f73e1977550004bc85398bda429cbfb'
SETUP_APP_SHA256 = '7d72d07df672b4929a1d20f5fd5f1c315efd5776beae1a22fa3e9faa29982084'
CONTACTS_SETUP_SHA256 = 'becc9ab7436ab794b31cd1d4e0025705cf20ebb6da1c2194ae9abdc2f83ff05e'
OPEN_TRACKS_SETUP_SHA256 = 'c6f90489d80ebb9f843fb6d72cdbea7d8bb3f5c266dfd4b58665968fac67db1b'
# The setups that end with a grant's dialog (GRANTED_BY_DIALOG).
DIALOG_SETUP_SHA256 = {
    'MarkorApp': '2b905b9e72698a78000419459c6e5847ab10de6613f8cfb632a07d62b0df02cb',
    'SimpleGalleryProApp': 'a6172ef87ecf3ea89070acce919d65b7131f0e82534d28206107f32d6c376a01',
    'VlcApp': '08c7023c0c524e2d4287780081d6ef6d99aacde7fe8db439ee763a4cd0fb1485',
    'SimpleSMSMessengerApp': 'ef93410c97f913cbbf425b5c9abed82229f2b456bb7b85fb12fc247180cbc51e',
}


def use_snapshot_folder() -> None:
  """Points AndroidWorld's snapshots at `SNAPSHOT_DATA`, for the setup and for every task's restore."""
  device_constants.SNAPSHOT_DATA = SNAPSHOT_DATA


def _package(app_name: str) -> str:
  return adb_utils.extract_package_name(adb_utils.get_adb_activity(app_name))


def _shell(env: interface.AsyncEnv, *words: str) -> None:
  adb_utils.check_ok(adb_utils.issue_generic_request(['shell', *words], env.controller), f'Failed: {" ".join(words)}.')


def contacts(env: interface.AsyncEnv) -> None:
  """Contacts on kestrel-aw's image: its onboarding as at the pin ("Skip"); the app asks for notifications only from its
  second launch on, and again at every launch until it is denied twice, so AndroidWorld's "Don't allow" is set as that
  answer leaves it: POST_NOTIFICATIONS denied, user-set and user-fixed."""
  package = _package(apps.ContactsApp.app_name)
  adb_utils.clear_app_data(package, env.controller)
  adb_utils.launch_app(apps.ContactsApp.app_name, env.controller)
  try:
    controller = tools.AndroidToolController(env=env.controller)
    time.sleep(2.0)
    controller.click_element('Skip')
    time.sleep(2.0)
  finally:
    adb_utils.close_app(apps.ContactsApp.app_name, env.controller)
  _shell(env, 'pm', 'revoke', package, 'android.permission.POST_NOTIFICATIONS')
  _shell(env, 'pm', 'set-permission-flags', package, 'android.permission.POST_NOTIFICATIONS', 'user-set', 'user-fixed')


def open_tracks(env: interface.AsyncEnv) -> None:
  """OpenTracks on kestrel-aw's image: the grants of the pin, and its "Allow" of the nearby-devices dialog, which Android
  13 lets the package manager give, as BLUETOOTH_SCAN and BLUETOOTH_CONNECT granted."""
  adb_utils.launch_app(apps.OpenTracksApp.app_name, env.controller)
  adb_utils.close_app(apps.OpenTracksApp.app_name, env.controller)
  package = _package('open tracks')
  for permission in ('ACCESS_COARSE_LOCATION', 'ACCESS_FINE_LOCATION', 'POST_NOTIFICATIONS', 'BLUETOOTH_SCAN', 'BLUETOOTH_CONNECT'):
    adb_utils.grant_permissions(package, f'android.permission.{permission}', env.controller)
  adb_utils.launch_app('activity tracker', env.controller)
  adb_utils.close_app('activity tracker', env.controller)


# The apps whose setup at the pin does not fit kestrel-aw's image, each with its setup there.
ON_THIS_IMAGE: dict[type, Callable[[interface.AsyncEnv], None]] = {
    apps.ContactsApp: contacts,
    apps.OpenTracksApp: open_tracks,
}


def _answer(env: interface.AsyncEnv, *words: str) -> str:
  return adb_utils.issue_generic_request(['shell', *words], env.controller).generic.output.decode()


# AndroidWorld snapshots only /data/data. These setup assets live on emulated external storage.
EXTERNAL_ASSETS = {
    apps.OsmAndApp.app_name: (apps.OsmAndApp.DEVICE_MAPS_PATH, apps.OsmAndApp.MAP_NAMES),
}


def _restore_asset(env: interface.AsyncEnv, directory: str, name: str, digest: str) -> None:
  path = file_utils.convert_to_posix_path(directory, name)

  def matches() -> bool:
    # A missing file is no failure of the request: a failed adb request makes android_env retry it, and its retry ends.
    return _answer(env, 'sha256sum', path, '2>/dev/null', '||', 'true').partition(' ')[0] == digest

  if matches():
    return
  source = os.path.join(os.environ['KESTREL_APP_CACHE'], name)
  if forwarder.sha256(source) != digest:
    raise lifecycle.RunAbort(f'Unverified cached asset: {name}')
  _shell(env, 'mkdir', '-p', directory)
  adb_utils.check_ok(file_utils.copy_file_to_device(source, path, env.controller))
  _shell(env, 'chcon', 'u:object_r:media_rw_data_file:s0', path)
  if not matches():
    raise lifecycle.RunAbort(f'Unverified device asset: {name}')


def restore_external_assets(env: interface.AsyncEnv, app_names: tuple[str, ...]) -> None:
  """Complete the task's snapshot restore from the app cache that Invoke-BenchmarkTrial checked."""
  for app_name in app_names:
    if app_name not in EXTERNAL_ASSETS:
      continue
    directory, names = EXTERNAL_ASSETS[app_name]
    try:
      locked = {item['file']: item['sha256'] for item in forwarder.read_lock()['apps']}
      for name in names:
        _restore_asset(env, directory, name, locked[name])
    except Exception as error:
      raise lifecycle.RunAbort(f'Failed to restore assets of {app_name}: {type(error).__name__}') from error


def _manages_all_files(app: type) -> Callable[[interface.AsyncEnv], bool]:
  return lambda env: 'allow' in _answer(env, 'appops', 'get', _package(app.app_name), 'MANAGE_EXTERNAL_STORAGE').split()


def _default_sms(env: interface.AsyncEnv) -> bool:
  """Whether the SMS role's holders, as dumpsys role lists them (Android 13 has no cmd role get-role-holders), name
  Simple SMS Messenger."""
  lines = _answer(env, 'dumpsys', 'role').splitlines()
  for index, line in enumerate(lines):
    if line.strip() == 'name=android.app.role.SMS' and index + 1 < len(lines) and lines[index + 1].strip().startswith('holders='):
      return _package(apps.SimpleSMSMessengerApp.app_name) in lines[index + 1].strip().removeprefix('holders=').split(',')
  return False


# The apps whose setup at the pin ends with a dialog that gives a grant, each with the read of that grant: Android shows
# the dialog only while the grant does not hold, so on a device that a setup has given it once (a clear of the app's data
# keeps its app-op and its role), the setup's click finds no dialog, and the app counts as set up when the grant holds.
GRANTED_BY_DIALOG: dict[type, Callable[[interface.AsyncEnv], bool]] = {
    apps.MarkorApp: _manages_all_files(apps.MarkorApp),
    apps.SimpleGalleryProApp: _manages_all_files(apps.SimpleGalleryProApp),
    apps.VlcApp: _manages_all_files(apps.VlcApp),
    apps.SimpleSMSMessengerApp: _default_sms,
}

def record_failure(env: interface.AsyncEnv, adb: forwarder.Adb, folder: str, app_name: str, attempt: int, error: Exception) -> None:
  """What the screen showed when [attempt] of [app_name]'s setup failed: the elements' texts and a screenshot, in
  `setup-failures`."""
  evidence = os.path.join(folder, EVIDENCE)
  os.makedirs(evidence, exist_ok=True)
  name = f"{app_name.replace(' ', '-')}-{attempt}"
  try:
    texts = sorted({e.text or e.content_description for e in env.controller.get_ui_elements() if e.text or e.content_description})
  except Exception as e:  # pylint: disable=broad-exception-caught
    texts = [f'the elements could not be read: {type(e).__name__}: {e}']
  record: dict[str, Any] = {'app': app_name, 'attempt': attempt, 'error': str(error), 'texts': texts}
  try:
    with open(os.path.join(evidence, f'{name}.png'), 'wb') as f:
      f.write(adb.capture('exec-out', 'screencap', '-p'))
  except Exception as e:  # pylint: disable=broad-exception-caught
    record['screenshot'] = f'not taken: {type(e).__name__}: {e}'
  with open(os.path.join(evidence, f'{name}.json'), 'w', encoding='utf-8', newline='\n') as f:
    json.dump(record, f, indent=2, sort_keys=True)
    f.write('\n')


def setup_apps(env: interface.AsyncEnv, adb: forwarder.Adb, folder: str) -> list[str]:
  """`setup.setup_apps` at the pin, each app set up as `setup.setup_app` does it, by its setup on this image where
  `ON_THIS_IMAGE` has one. Returns the names of the apps whose setup failed, each recorded by `record_failure`."""
  use_snapshot_folder()
  adb_utils.press_home_button(env.controller)
  adb_utils.set_root_if_needed(env.controller)
  failed = []
  for app in setup._APPS:  # pylint: disable=protected-access
    setup.maybe_install_app(app, env)
    for attempt in range(1, ATTEMPTS + 1):
      try:
        ON_THIS_IMAGE.get(app, app.setup)(env)
        break
      except ValueError as e:
        if app in GRANTED_BY_DIALOG and GRANTED_BY_DIALOG[app](env):
          break
        record_failure(env, adb, folder, app.app_name, attempt, e)
        if attempt == ATTEMPTS:
          failed.append(app.app_name)
    app_snapshot.save_snapshot(app.app_name, env.controller)
  return failed
